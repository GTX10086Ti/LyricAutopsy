package com.lyricautopsy.app.library

/** One learner-facing song identity policy shared by every screen. */
object SongDisplayName {
    const val UNTITLED = "未命名歌曲"
    const val UNKNOWN_ARTIST = "未知歌手"

    fun title(existing: String?, lrcTitle: String? = null, audioFileName: String? = null): String =
        titleOrNull(existing, lrcTitle, audioFileName) ?: UNTITLED

    fun artist(existing: String?, lrcArtist: String? = null): String =
        artistOrNull(existing, lrcArtist) ?: UNKNOWN_ARTIST

    fun titleOrNull(existing: String?, lrcTitle: String? = null, audioFileName: String? = null): String? =
        existing.clean() ?: lrcTitle.clean() ?: audioFileName.songTitle()

    fun artistOrNull(existing: String?, lrcArtist: String? = null): String? =
        existing.clean() ?: lrcArtist.clean()

    fun audioFileNameOrNull(value: String?): String? {
        val name = value.clean() ?: return null
        return name.takeUnless {
            it.equals("未知文件名", ignoreCase = true) ||
                it.contains("://") || '/' in it || '\\' in it
        }
    }

    private fun String?.clean(): String? = this?.trim()?.takeIf(String::isNotEmpty)

    private fun String?.songTitle(): String? {
        val name = audioFileNameOrNull(this) ?: return null
        val dot = name.lastIndexOf('.')
        return (if (dot > 0) name.substring(0, dot) else name).trim().takeIf(String::isNotEmpty)
    }
}
