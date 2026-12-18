package com.lyricautopsy.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

/**
 * Ticket 18 / S4.02–04 · Stories 33–34, 46 · Database §§2, 5–6.
 *
 * Pure presentation rules for the lyric management list: editable display
 * name fallback, language + line count + translation coverage + word timing
 * metadata, import date in the app's existing timestamp format, protected
 * current/sole deletion wording and rename name validation.
 */
class LyricVersionManagementTest {
    private fun summary(
        displayName: String = "晚风双语.lrc",
        fileName: String? = null,
        primaryLanguage: String? = "en",
        isMixedLanguage: Boolean = false,
        createdAt: Long = 1_700_000_000_000L,
        lineCount: Int = 6,
        translatedLineCount: Int = 1,
        wordTimedLineCount: Int = 0,
        isActive: Boolean = false,
        versionUuid: String = "v-1",
    ) = LyricVersionSummary(
        versionUuid = versionUuid,
        displayName = displayName,
        fileName = fileName,
        primaryLanguage = primaryLanguage,
        isMixedLanguage = isMixedLanguage,
        createdAt = createdAt,
        lineCount = lineCount,
        translatedLineCount = translatedLineCount,
        wordTimedLineCount = wordTimedLineCount,
        isActive = isActive,
    )

    @Test
    fun displayNameFallsBackToFileNameThenLocalizedFallback() {
        assertEquals("晚风 · 校订版", lyricVersionDisplayName("  晚风 · 校订版  ", "ignored.lrc"))
        assertEquals("legacy.lrc", lyricVersionDisplayName("   ", "  legacy.lrc  "))
        assertEquals("晚风双语.lrc", lyricVersionDisplayName(null, "晚风双语.lrc"))
        assertEquals("未命名歌词", lyricVersionDisplayName(null, null))
        assertEquals("未命名歌词", lyricVersionDisplayName("", "   "))
        assertEquals("unused.lrc", lyricVersionDisplayName(null, "unused.lrc"))
    }

    @Test
    fun metaLabelShowsLanguageLineCountCoverageAndWordTiming() {
        assertEquals("英语 · 6 句 · 1 句有译文", lyricVersionMetaLabel(summary()))
        assertEquals(
            "英语 · 6 句 · 1 句有译文 · 逐词时间",
            lyricVersionMetaLabel(summary(wordTimedLineCount = 2)),
        )
        assertEquals(
            "英语 · 混合语言 · 6 句 · 1 句有译文 · 逐词时间",
            lyricVersionMetaLabel(summary(isMixedLanguage = true, wordTimedLineCount = 1)),
        )
        assertEquals(
            "日语 · 0 句 · 0 句有译文",
            lyricVersionMetaLabel(
                summary(primaryLanguage = "ja", lineCount = 0, translatedLineCount = 0),
            ),
        )
        assertEquals(
            "未知（待检测） · 2 句 · 0 句有译文",
            lyricVersionMetaLabel(
                summary(primaryLanguage = null, lineCount = 2, translatedLineCount = 0),
            ),
        )
        assertEquals(
            "fr · 2 句 · 0 句有译文",
            lyricVersionMetaLabel(
                summary(primaryLanguage = "fr", lineCount = 2, translatedLineCount = 0),
            ),
        )
    }

    @Test
    fun importDateUsesExistingAppTimestampFormat() {
        assertEquals(
            "2023-11-14 22:13 导入",
            lyricVersionImportDateLabel(
                createdAt = 1_700_000_000_000L,
                timeZone = TimeZone.getTimeZone("UTC"),
                locale = Locale.CHINA,
            ),
        )
    }

    @Test
    fun deleteProtectionCoversCurrentAndSoleVersions() {
        val active = summary(versionUuid = "a", isActive = true)
        val inactive = summary(versionUuid = "b", isActive = false)
        assertEquals(
            "当前版本受保护，请先切换",
            lyricVersionDeleteProtectionMessage(active, versionCount = 3),
        )
        assertEquals(
            "当前且唯一的歌词版本受保护，无法删除",
            lyricVersionDeleteProtectionMessage(active, versionCount = 1),
        )
        assertNull(lyricVersionDeleteProtectionMessage(inactive, versionCount = 3))
        assertNull(lyricVersionDeleteProtectionMessage(inactive, versionCount = 2))
    }

    @Test
    fun renameTrimsAndRejectsBlankNames() {
        assertEquals("新名字", normalizeLyricVersionName("  新名字  "))
        assertEquals("晚风 · 校订版", normalizeLyricVersionName("晚风 · 校订版"))
        assertNull(normalizeLyricVersionName("   "))
        assertNull(normalizeLyricVersionName(""))
    }

    @Test
    fun switchNoticeAndHintUseTheS409Wording() {
        assertEquals("已启用「晚风 · 校订版」", lyricVersionSwitchedNotice("晚风 · 校订版"))
        assertEquals(
            "整曲进度保留，旧版练习已停止",
            LYRIC_VERSION_SWITCH_HINT,
        )
        assertEquals(
            LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_STALE_ERROR),
            LyricVersionSwitchOutcome.Rejected("未能切换：当前歌词版本已变化，请重试"),
        )
        assertEquals(
            "未能切换：所选歌词版本不存在或不属于这首歌",
            LYRIC_VERSION_SWITCH_MISSING_ERROR,
        )
    }
}
