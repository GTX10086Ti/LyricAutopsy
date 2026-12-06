package com.lyricautopsy.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test
    fun `all five states are visible and distinguishable`() {
        val states = listOf(
            ImportState.Waiting,
            ImportState.Parsing,
            ImportState.Writing,
            ImportState.Success("已保存"),
            ImportState.Failure(ImportStage.WRITING, "写库失败"),
        )

        assertEquals(5, states.map { it.stateTag() }.toSet().size)
        assertEquals(5, states.map { it.stateLabel() }.toSet().size)
        assertEquals(5, states.map { it.progressText() }.toSet().size)

        assertEquals("import_state_waiting", ImportState.Waiting.stateTag())
        assertEquals("import_state_parsing", ImportState.Parsing.stateTag())
        assertEquals("import_state_writing", ImportState.Writing.stateTag())
        assertEquals("import_state_success", ImportState.Success("ok").stateTag())
        assertEquals("import_state_failure", ImportState.Failure(ImportStage.PARSING, "x").stateTag())

        assertEquals(ImportStage.WAITING, ImportState.Waiting.currentStage)
        assertEquals(ImportStage.PARSING, ImportState.Parsing.currentStage)
        assertEquals(ImportStage.WRITING, ImportState.Writing.currentStage)
        assertEquals(ImportStage.SUCCESS, ImportState.Success("ok").currentStage)
        assertEquals(
            ImportStage.PARSING,
            ImportState.Failure(ImportStage.PARSING, "x").currentStage,
        )
    }

    @Test
    fun `cancellation is offered in waiting parsing and writing only`() {
        assertTrue(ImportState.Waiting.canCancel())
        assertTrue(ImportState.Parsing.canCancel())
        assertTrue(ImportState.Writing.canCancel())
        assertFalse(ImportState.Success("ok").canCancel())
        assertFalse(ImportState.Failure(ImportStage.WRITING, "x").canCancel())
    }

    @Test
    fun `every failure names its stage and an explicit next action`() {
        val cases = listOf(
            ImportRecoveryAction.RESELECT_FILES to ImportStage.PARSING,
            ImportRecoveryAction.RETRY to ImportStage.WRITING,
            ImportRecoveryAction.RELINK_AUDIO to ImportStage.WRITING,
        )
        cases.forEach { (action, stage) ->
            val failure = ImportState.Failure(stage, "原因", action)
            assertEquals(stage, failure.stage)
            assertTrue(failure.statusText()!!.contains(stage.displayLabel))
            assertTrue(failure.nextActionText()!!.contains(action.displayLabel))
            assertTrue(failure.nextActionText()!!.contains(action.hint))
        }
        assertEquals(null, ImportState.Waiting.nextActionText())
    }

    @Test
    fun `failure defaults to reselecting files`() {
        val failure = ImportState.Failure(ImportStage.PARSING, "格式错误")
        assertEquals(ImportRecoveryAction.RESELECT_FILES, failure.recovery)
        assertTrue(failure.nextActionText()!!.contains("重新选择文件"))
    }
}
