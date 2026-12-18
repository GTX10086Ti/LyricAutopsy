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
        assertEquals("Midnight Static.lrc", failure.fileName)
        assertTrue(failure.reason.startsWith("第 2 行"))
        assertTrue(failure.reason.contains("秒"))
        assertTrue(failure.reason.contains("重新选择"))
    }

    @Test
    fun `empty zero byte or whitespace only lrc is rejected with file specific reason`() {
        listOf("", "   \n\t\n", "\uFEFF\n").forEach { content ->
            val environment = FakeEnvironment(displayName = "empty.lrc", text = content)
            val outcome = LrcImportInteractor(environment).load(
                "content://provider/lrc/empty",
                hasReadGrant = true,
            )

            val failure = outcome as LrcLoadOutcome.Failure
            assertEquals("empty.lrc", failure.fileName)
            assertTrue(failure.reason.contains("为空"))
            assertTrue(failure.reason.contains("重新选择"))
        }
    }

    @Test
    fun `plain wrong content text is rejected instead of previewed`() {
        val environment = FakeEnvironment(
            displayName = "notes.txt",
            text = "This is a plain note without timestamps\n",
        )
        val outcome = LrcImportInteractor(environment).load(
            "content://provider/lrc/plain",
            hasReadGrant = true,
        )

        val failure = outcome as LrcLoadOutcome.Failure
        assertEquals("notes.txt", failure.fileName)
        assertTrue(failure.reason.contains("第 1 行"))
        assertTrue(failure.reason.contains("时间戳"))
        assertTrue(failure.reason.contains("重新选择"))
    }

    @Test
    fun `valid lrc with generic content is accepted and raw source kept verbatim`() {
        val raw = "\uFEFF[00:03.00]Hello\r\n[00:05.00]World\r\n"
        val environment = FakeEnvironment(displayName = "generic.bin", text = raw)
        val outcome = LrcImportInteractor(environment).load(
            "content://provider/lrc/generic",
            hasReadGrant = true,
        )

        val success = outcome as LrcLoadOutcome.Success
        assertEquals("generic.bin", success.fileName)
        assertEquals(raw, success.rawText)
        assertEquals(2, success.result.lines.size)
        assertEquals("Hello", success.result.lines[0].text)
    }

    @Test
    fun `missing read grant names the selected file`() {
        val environment = FakeEnvironment(displayName = "lyrics.lrc", text = "[00:03.00]Hello\n")
        val outcome = LrcImportInteractor(environment).load(
            "content://provider/lrc/no-grant",
            hasReadGrant = false,
        )

        val failure = outcome as LrcLoadOutcome.Failure
        assertEquals("lyrics.lrc", failure.fileName)
        assertTrue(failure.reason.contains("读取权限"))
        assertEquals(0, environment.readCalls)
    }

    @Test
    fun `successful load preserves exact decoded source and row metadata before cleanup`() {
        val raw = "\uFEFF[ti:Title]\r\n  [00:03.00]  Hello  \r\n\r\n[00:05.00]<00:05.50>World<00:06.00>"
        val environment = FakeEnvironment(displayName = "exact.lrc", text = raw)
        val outcome = LrcImportInteractor(environment).load(
            "content://provider/lrc/exact",
            hasReadGrant = true,
        )

        val success = outcome as LrcLoadOutcome.Success
        assertEquals(raw, success.rawText)
        assertEquals(2, success.result.lines.size)
        assertEquals("  [00:03.00]  Hello  ", success.result.lines[0].rawSourceLine)
        assertEquals(2, success.result.lines[0].lineNumber)
        assertEquals(raw.indexOf("  [00:03.00]"), success.result.lines[0].sourceRowStartOffset)
        assertEquals("Hello", success.result.lines[0].text)
        assertEquals("[00:05.00]<00:05.50>World<00:06.00>", success.result.lines[1].rawSourceLine)
        assertEquals(4, success.result.lines[1].lineNumber)
        assertEquals(listOf("[00:05.00]", "<00:05.50>", "<00:06.00>"), success.result.lines[1].sourceMarkers.map { it.tagText })
        assertEquals("Title", success.result.title)
    }

    @Test
    fun `large source over two megabytes keeps exact raw text`() {
        val raw = "[ti:" + "x".repeat(2_200_000) + "]\r\n[00:01.00]Hello\r\n"
        val environment = FakeEnvironment(displayName = "large.lrc", text = raw)
        val outcome = LrcImportInteractor(environment).load(
            "content://provider/lrc/large",
            hasReadGrant = true,
        )

        val success = outcome as LrcLoadOutcome.Success
        assertTrue(success.rawText.length > 2_000_000)
        assertEquals(raw, success.rawText)
        assertEquals(1, success.result.lines.size)
        assertEquals("Hello", success.result.lines.single().text)
        assertEquals(
            raw.indexOf("[00:01.00]"),
            success.result.lines.single().sourceRowStartOffset,
        )
    }
}
