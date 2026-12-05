package com.lyricautopsy.app.trackbundle

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject

/** Reads metadata through a content-URI-compatible path; no file path or network call. */
class AndroidAudioMetadataReader @Inject constructor(
    @ApplicationContext private val context: Context,
) : AudioMetadataReader {
    override fun read(uriString: String): AudioMetadataReadOutcome {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, Uri.parse(uriString))
            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.trim()
                ?.toLongOrNull()
            AudioMetadataReadOutcome.Success(AudioMetadata.from(title, artist, durationMs))
        } catch (exception: Exception) {
            AudioMetadataReadOutcome.Failure(
                "无法读取音频元数据：${exception.message ?: "未知错误"}",
            )
        } finally {
            release(retriever)
        }
    }

    private fun release(retriever: MediaMetadataRetriever) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                retriever.close()
            } else {
                @Suppress("DEPRECATION")
                retriever.release()
            }
        } catch (_: IOException) {
            // Metadata may still be valid; a release failure must not discard the read.
        } catch (_: RuntimeException) {
            // Same rationale as above.
        }
    }
}
