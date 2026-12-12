package com.lyricautopsy.app.baseline

import com.lyricautopsy.app.PrimaryDestination
import javax.inject.Inject

/** Local, offline baseline content. No account, cloud or remote media is used. */
class LocalBaselineContentProvider @Inject constructor() : BaselineContentProvider {
    override fun summary(destination: PrimaryDestination): String = when (destination) {
        PrimaryDestination.SongLearning ->
            "学歌：从本地曲库导入歌曲，浏览歌词并学习词条。"
        PrimaryDestination.GlobalReview ->
            "背词：在本地复习已收藏的词条，并查看它们在歌曲中的出现位置。"
    }
}
