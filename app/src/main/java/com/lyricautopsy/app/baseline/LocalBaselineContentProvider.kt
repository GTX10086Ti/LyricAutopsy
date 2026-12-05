package com.lyricautopsy.app.baseline

import com.lyricautopsy.app.PrimaryDestination
import javax.inject.Inject

/** Local, offline baseline content. No account, cloud or remote media is used. */
class LocalBaselineContentProvider @Inject constructor() : BaselineContentProvider {
    override fun summary(destination: PrimaryDestination): String = when (destination) {
        PrimaryDestination.SongLearning ->
            "学歌：本地优先。后续将在此查看本地歌曲、歌词时间轴与词条。"
        PrimaryDestination.GlobalReview ->
            "背词：本地优先。后续将在此按语言进行全局复习。"
    }
}
