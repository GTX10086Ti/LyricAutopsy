package com.lyricautopsy.app.library

import org.junit.Assert.assertEquals
import org.junit.Test

class ImportStateTest {
    @Test
    fun `failure keeps the failed stage and a recoverable reason`() {
        val failure = ImportState.Failure(
            stage = ImportStage.PARSING,
            reason = "LRC 文件无法解析",
        )

        assertEquals(ImportStage.PARSING, failure.stage)
        assertEquals("LRC 文件无法解析", failure.reason)
        assertEquals("导入失败（阶段：解析歌词）：LRC 文件无法解析", failure.statusText())
    }

    @Test
    fun `waiting has no status text until an import stage starts`() {
        assertEquals(null, ImportState.Waiting.statusText())
        assertEquals("正在解析歌词...", ImportState.Parsing.statusText())
        assertEquals("正在写入本机曲库...", ImportState.Writing.statusText())
    }
}
