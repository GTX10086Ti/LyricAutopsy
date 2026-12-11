package com.lyricautopsy.app.migration

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject

/**
 * Synchronous access to the bytes behind a stored locator.
 *
 * Deliberately **not** suspend: the packager drives it from whatever dispatcher
 * the caller chose, and a JVM test can hand in a fake without a coroutine
 * runtime. [displayName] and [byteSize] return null when the answer is unknown
 * or unavailable (they are advisory metadata), while [open] returns null when
 * the document is gone and throws [IOException] when it exists but cannot be
 * read — that distinction is what separates MISSING from UNCOPYABLE in the
 * exported record.
 */
interface MigrationAudioReader {
    /** Display name reported by the provider, or null when it cannot be asked. */
    fun displayName(locator: String): String?

    /** Byte size reported by the provider, or null when unknown. */
    fun byteSize(locator: String): Long?

    /** An open stream, or null when the document no longer exists. */
    fun open(locator: String): InputStream?
}

/**
 * Android implementation over SAF/content URIs and plain files.
 *
 * Only schemes the app itself stores are resolved: a `content://` locator goes
 * through [android.content.ContentResolver], a `file://` locator through
 * [File], and anything else (a remote URL left over from an older import) is
 * reported as unknown/missing. Nothing is downloaded, so a remote locator can
 * never silently become a packaged file.
 */
class AndroidMigrationAudioReader @Inject constructor(
    @ApplicationContext private val context: Context,
) : MigrationAudioReader {
    override fun displayName(locator: String): String? = when {
        isContent(locator) -> queryColumn(locator, OpenableColumns.DISPLAY_NAME)
        isFile(locator) -> fileFor(locator)?.name
        else -> null
    }

    override fun byteSize(locator: String): Long? = when {
        isContent(locator) -> queryLong(locator, OpenableColumns.SIZE)
        isFile(locator) -> fileFor(locator)?.takeIf { it.isFile }?.length()
        else -> null
    }

    override fun open(locator: String): InputStream? = when {
        isContent(locator) -> try {
            context.contentResolver.openInputStream(Uri.parse(locator))
        } catch (failure: SecurityException) {
            // A stale grant is a real read failure, not "the file is gone".
            throw IOException("没有读取该音频文件的权限", failure)
        }
        isFile(locator) -> fileFor(locator)?.takeIf { it.isFile }?.inputStream()
        else -> null
    }

    /**
     * Reads one provider column, treating a query failure as "unknown".
     *
     * Size and name are advisory metadata used for the estimate and the display
     * name; a stale grant or a provider that refuses the query must make them
     * unknown rather than abort the whole export. The actual bytes are read by
     * [open], which does surface failures.
     */
    private fun queryColumn(locator: String, column: String): String? = try {
        context.contentResolver.query(
            Uri.parse(locator),
            arrayOf(column),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }
    } catch (failure: RuntimeException) {
        null
    }

    private fun queryLong(locator: String, column: String): Long? = try {
        context.contentResolver.query(
            Uri.parse(locator),
            arrayOf(column),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }
    } catch (failure: RuntimeException) {
        null
    }

    private fun isContent(locator: String): Boolean =
        locator.startsWith("content://", ignoreCase = true)

    private fun isFile(locator: String): Boolean =
        locator.startsWith("file://", ignoreCase = true)

    private fun fileFor(locator: String): File? =
        Uri.parse(locator).path?.let(::File)
}
