package com.lyricautopsy.app.language

import com.lyricautopsy.app.data.LanguagePackInstallationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguagePackFormattingTest {
    @Test
    fun `zero and small sizes keep exact bytes`() {
        assertEquals("0 B", formatByteSize(0L))
        assertEquals("512 B", formatByteSize(512L))
    }

    @Test
    fun `megabyte sizes are human readable`() {
        assertEquals("9.0 MB", formatByteSize(9_437_184L))
        assertEquals("1.0 KB", formatByteSize(1024L))
    }

    @Test
    fun `installation state labels are explicit text`() {
        assertEquals(
            "已安装",
            installationLabel(LanguagePackInstallationState.INSTALLED.storageKey),
        )
        val missing = installationLabel(LanguagePackInstallationState.MISSING.storageKey)
        assertTrue(missing.contains("未安装"))
        assertTrue(installationLabel("UNKNOWN").contains("未知状态"))
    }

    @Test
    fun `uninitialized state label is explicit instead of a loading hint`() {
        val label = installationLabel(
            LanguagePackInstallationState.MISSING.storageKey,
            uninitialized = true,
        )
        assertTrue(label.contains("未安装"))
        assertTrue(label.contains("尚未初始化"))
    }
}
