package com.lyricautopsy.app.vocabulary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VocabularyImportInteractorTest {
    private class FakeEnvironment(
        var displayName: String = "commute.csv",
        var bytes: ByteArray = "headword,meaning\nsaw,cut\n".toByteArray(Charsets.UTF_8),
        var readFailure: RuntimeException? = null,
        var nameFailure: RuntimeException? = null,
    ) : VocabularyImportEnvironment {
        var reads = 0
        override fun resolveDisplayName(uriString: String): String {
            nameFailure?.let { throw it }
            return displayName
        }

        override fun readBytes(uriString: String): ByteArray {
            reads += 1
            readFailure?.let { throw it }
            return bytes
        }
    }

    @Test
    fun readsUtf8IncludingBomAndReturnsFileName() {
        val env = FakeEnvironment(
            displayName = "通勤.csv",
            bytes = "\uFEFFheadword,meaning\nsaw,cut\n".toByteArray(Charsets.UTF_8),
        )
        val outcome = VocabularyImportInteractor(env).load("content://fixture/vocab/1", hasReadGrant = true)

        val success = outcome as VocabularyLoadOutcome.Success
        assertEquals("通勤.csv", success.fileName)
        assertTrue(success.rawText.startsWith("\uFEFF"))
        assertEquals(1, env.reads)
    }

    @Test
    fun missingGrantNeverReadsContentAndExplainsPermission() {
        val env = FakeEnvironment()
        val outcome = VocabularyImportInteractor(env).load("content://fixture/vocab/1", hasReadGrant = false)

        val failure = outcome as VocabularyLoadOutcome.Failure
        assertEquals("commute.csv", failure.fileName)
        assertTrue(failure.reason.contains("读取权限"))
        assertEquals(0, env.reads)
    }

    @Test
    fun securityFailureUnreadableContentAndUnknownNameAreExplained() {
        val securityEnv = FakeEnvironment(
            readFailure = VocabularyReadException("没有读取该词库文件的权限，请重新选择词库文件。"),
        )
        val security = VocabularyImportInteractor(securityEnv)
            .load("content://fixture/vocab/lost", hasReadGrant = true) as VocabularyLoadOutcome.Failure
        assertTrue(security.reason.contains("权限"))
        assertEquals("commute.csv", security.fileName)

        val ioEnv = FakeEnvironment(readFailure = VocabularyReadException("读取词库文件失败：设备已断开，请重新选择词库文件。"))
        val io = VocabularyImportInteractor(ioEnv)
            .load("content://fixture/vocab/unreadable", hasReadGrant = true) as VocabularyLoadOutcome.Failure
        assertTrue(io.reason.contains("读取词库文件失败"))

        val unknownNameEnv = FakeEnvironment(nameFailure = IllegalStateException("query failed"))
        val unknown = VocabularyImportInteractor(unknownNameEnv)
            .load("content://fixture/vocab/1", hasReadGrant = true) as VocabularyLoadOutcome.Success
        assertEquals("未知文件名", unknown.fileName)
    }

    @Test
    fun emptyOrBlankContentAndInvalidUtf8AreRejected() {
        val empty = VocabularyImportInteractor(FakeEnvironment(bytes = ByteArray(0)))
            .load("content://fixture/vocab/1", hasReadGrant = true) as VocabularyLoadOutcome.Failure
        assertTrue(empty.reason.contains("文件为空"))

        val bomOnly = VocabularyImportInteractor(
            FakeEnvironment(bytes = "\uFEFF  \n".toByteArray(Charsets.UTF_8)),
        ).load("content://fixture/vocab/1", hasReadGrant = true) as VocabularyLoadOutcome.Failure
        assertTrue(bomOnly.reason.contains("文件为空"))

        val invalidUtf8 = VocabularyImportInteractor(
            FakeEnvironment(bytes = byteArrayOf(0xC3.toByte(), 0x28, 0x0A)),
        ).load("content://fixture/vocab/1", hasReadGrant = true) as VocabularyLoadOutcome.Failure
        assertTrue(invalidUtf8.reason.contains("UTF-8"))
    }
}
