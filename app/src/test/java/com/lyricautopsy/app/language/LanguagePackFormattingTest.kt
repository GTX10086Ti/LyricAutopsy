package com.lyricautopsy.app.language

import com.lyricautopsy.app.data.LanguagePackCatalog
import com.lyricautopsy.app.data.LanguagePackInstallationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun `bundled core pack stays installed even before its row is seeded`() {
        val label = installationLabel(
            LanguagePackInstallationState.INSTALLED.storageKey,
            uninitialized = true,
        )
        assertTrue(label.contains("已安装"))
        assertTrue(label.contains("内置核心包"))
        assertFalse(label.contains("未安装"))
    }

    @Test
    fun `size note depends on whether the pack is the built-in core pack`() {
        assertTrue(LanguagePackCatalog.sizeNote(LanguagePackCatalog.ENGLISH_CORE_VERSION) ==
            LanguagePackCatalog.CORE_SIZE_NOTE)
        assertTrue(LanguagePackCatalog.sizeNote(LanguagePackCatalog.PLACEHOLDER_VERSION) ==
            LanguagePackCatalog.PLACEHOLDER_SIZE_NOTE)
    }
}
