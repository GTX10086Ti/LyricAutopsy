package com.lyricautopsy.app.data

import kotlinx.coroutines.flow.Flow

/**
 * Narrow read seam for the media source of one track. Kept separate from the
 * import seam so the detail screen can observe audio health without gaining
 * write access.
 */
interface TrackMediaSourceDataSource {
    fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?>
}
