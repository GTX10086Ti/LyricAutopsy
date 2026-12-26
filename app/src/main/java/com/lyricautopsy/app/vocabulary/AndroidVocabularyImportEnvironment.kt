package com.lyricautopsy.app.vocabulary

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject

/** Real content-URI reader for a selected voucher file. Read access only. */
class AndroidVocabularyImportEnvironment @Inject constructor(
    @ApplicationContext private val context: Context,
) : VocabularyImportEnvironment {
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

    override fun readBytes(uriString: String): ByteArray {
        val uri = Uri.parse(uriString)
        val stream: InputStream = try {
            if (uri.scheme == "file") {
                val path = uri.path
                if (path.isNullOrEmpty()) {
                    throw VocabularyReadException(
                        "无法打开所选词库文件，请检查文件是否存在或重新选择。",
                    )
                }
                File(path).inputStream()
            } else {
                context.contentResolver.openInputStream(uri)
                    ?: throw VocabularyReadException(
                        "无法打开所选词库文件，请检查文件是否存在或重新选择。",
                    )
            }
        } catch (exception: VocabularyReadException) {
            throw exception
        } catch (_: SecurityException) {
            throw VocabularyReadException("没有读取该词库文件的权限，请重新选择词库文件。")
        } catch (_: IOException) {
            throw VocabularyReadException("无法打开所选词库文件，请检查文件是否存在或重新选择。")
        }
        return stream.use { input ->
            try {
                input.readBytes()
            } catch (_: SecurityException) {
                throw VocabularyReadException("没有读取该词库文件的权限，请重新选择词库文件。")
            } catch (exception: IOException) {
                throw VocabularyReadException(
                    "读取词库文件失败：${exception.message ?: "I/O 错误"}，请重新选择词库文件。",
                )
            }
        }
    }
}
