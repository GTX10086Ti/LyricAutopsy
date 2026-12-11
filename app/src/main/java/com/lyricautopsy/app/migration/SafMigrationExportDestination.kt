package com.lyricautopsy.app.migration

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException
import java.io.OutputStream

/**
 * SAF-backed [MigrationExportDestination].
 *
 * The document is only opened after the complete, verified package exists in
 * the app-private temp directory. If cancellation or a write failure happens
 * after that point, [delete] removes the partial document rather than letting
 * a learner import a truncated backup later.
 */
class SafMigrationExportDestination(
    private val context: Context,
    private val uri: Uri,
) : MigrationExportDestination {
    @Throws(IOException::class)
    override fun openOutput(): OutputStream =
        context.contentResolver.openOutputStream(uri)
            ?: throw IOException("无法写入所选文件，请重新选择保存位置")

    @Throws(IOException::class)
    override fun delete() {
        val deleted = try {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        } catch (security: SecurityException) {
            throw IOException("无权限删除未完成的备份文件：${security.message ?: "未知错误"}")
        }
        if (!deleted) {
            throw IOException("无法删除未完成的备份文件，请手动删除后重试")
        }
    }
}
