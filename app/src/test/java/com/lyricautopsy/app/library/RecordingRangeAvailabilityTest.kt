package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingRangeAvailabilityTest {
    private fun line(end: Long) = LyricLineEntity(
        trackId = 1, versionUuid = "v", lineOrder = 1, rawStartTimeMs = 1_500,
        rawEndTimeMs = end, rawLineNumber = 1, rawText = "line", startTimeMs = 1_500,
        endTimeMs = end, timingSource = "RAW", normalizedText = "line", language = null,
        inlineTimingMs = null, validityState = LyricLineValidityState.VALID.storageKey,
    )

    @Test fun `out of range line is disabled with visible reason and original in range remains playable`() {
        val line = line(3_500)
        assertFalse(isLyricRangeAvailable(line, 2_000))
        assertEquals("该句时间 0:01–0:03 超出当前录音时长 0:02，无法播放。", lyricRangeUnavailableReason(line, 2_000))
        assertTrue(isLyricRangeAvailable(line, 4_000))
        assertNull(lyricRangeUnavailableReason(line, 4_000))
    }

    @Test fun `unknown duration does not invent a playback boundary`() {
        assertTrue(isLyricRangeAvailable(line(3_500), null))
        assertNull(lyricRangeUnavailableReason(line(3_500), null))
    }
}
