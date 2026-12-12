package com.lyricautopsy.app

import com.lyricautopsy.app.baseline.LocalBaselineContentProvider
import com.lyricautopsy.app.model.SupportedLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BaselineContractTest {
    private val contentProvider = LocalBaselineContentProvider()

    @Test
    fun `first release supports English and Japanese language tags`() {
        assertEquals(
            listOf("en", "ja"),
            SupportedLanguage.entries.map { it.tag },
        )
    }

    @Test
    fun `baseline content stays local for both destinations`() {
        PrimaryDestination.entries.forEach { destination ->
            val summary = contentProvider.summary(destination)
            assertTrue(summary.contains("本地"))
            assertFalse(summary.contains("后续将"))
        }
        assertTrue(contentProvider.summary(PrimaryDestination.SongLearning).contains("导入歌曲"))
        assertTrue(contentProvider.summary(PrimaryDestination.GlobalReview).contains("复习已收藏"))
    }
}
