package com.lyricautopsy.app.lyricimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcImportInteractorTest {
    private class FakeEnvironment(
        private val displayName: String = "Midnight Static.lrc",
        private val text: String? = null,
        private val readError: String? = null,
    ) : LrcImportEnvironment {
        var readCalls = 0
            private set

        override fun resolveDisplayName(uriString: String): String = displayName

        override fun readText(uriString: String): String {
            readCalls += 1
            readError?.let { throw LrcReadException(it) }
            return text ?: throw LrcReadException("文件为空或无法读取")
        }
    }

    @Test
    fun `loads and parses lrc content through the environment`() {
        val environment = FakeEnvironment(text = "[00:03.00]Hello\n")
        val interactor = LrcImportInteractor(environment)

        val outcome = interactor.load("content://provider/lrc/1", hasReadGrant = true)

        assertTrue(outcome is LrcLoadOutcome.Success)
        val success = outcome as LrcLoadOutcome.Success
        assertEquals("Midnight Static.lrc", success.fileName)
        assertEquals(1, success.result.lines.size)
        assertEquals(3_000L, success.result.lines[0].startTimeMs)
        assertEquals(1, environment.readCalls)
    }

    @Test
    fun `missing read grant is reported before reading`() {
        val environment = FakeEnvironment(text = "[00:03.00]Hello\n")

        val outcome = LrcImportInteractor(environment).load("content://provider/lrc/2", hasReadGrant = false)

        val failure = outcome as LrcLoadOutcome.Failure
        assertTrue(failure.reason.contains("读取权限"))
        assertEquals(0, environment.readCalls)
    }

    @Test
    fun `read failures identify the cause`() {
        val environment = FakeEnvironment(readError = "文件已被移动")
        val outcome = LrcImportInteractor(environment).load("content://provider/lrc/3", hasReadGrant = true)

        val failure = outcome as LrcLoadOutcome.Failure
        assertEquals("Midnight Static.lrc", failure.fileName)
        assertTrue(failure.reason.contains("文件已被移动"))
    }

    @Test
    fun `parse failures carry line number into user visible reason`() {
        val environment = FakeEnvironment(text = "[00:01.00]Good\n[00:75.00]Bad\n")
        val outcome = LrcImportInteractor(environment).load("content://provider/lrc/4", hasReadGrant = true)

        val failure = outcome as LrcLoadOutcome.Failure
        assertTrue(failure.reason.startsWith("第 2 行"))
        assertTrue(failure.reason.contains("秒"))
    }
}
