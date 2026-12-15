package com.lyricautopsy.app.lyricimport

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject

/** Real content-URI reader for a selected LRC document. Read access only. */
class AndroidLrcImportEnvironment @Inject constructor(
    @ApplicationContext private val context: Context,
) : LrcImportEnvironment {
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

    override fun readText(uriString: String): String {
        val uri = Uri.parse(uriString)
        val stream = try {
            context.contentResolver.openInputStream(uri)
        } catch (exception: SecurityException) {
            throw LrcReadException("没有读取该 LRC 文件的权限，请重新选择 LRC 文件。")
        } ?: throw LrcReadException("无法打开所选 LRC 文件，请检查文件是否存在或重新选择。")
        return stream.use { input ->
            try {
                input.bufferedReader(Charsets.UTF_8).use { reader -> reader.readText() }
            } catch (exception: SecurityException) {
                throw LrcReadException("没有读取该 LRC 文件的权限，请重新选择 LRC 文件。")
            } catch (exception: IOException) {
                throw LrcReadException(
                    "读取 LRC 文件失败：${exception.message ?: "I/O 错误"}，请重新选择 LRC 文件。",
                )
            }
        }
    }
}
