package com.lyricautopsy.app.lyricimport

import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_CUSTOM
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_SAME_TIME
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_SPACE_BOUNDARY
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_SPACES
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_TAB
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_UNTIMED_NEXT

/**
 * File-wide split rules through Ticket 08.
 *
 * [storageKey] is exactly what `lyric_versions.splitRule` stores. Later tickets
 * add their own rules without changing these values.
 */
enum class LyricSplitRule(val storageKey: String) {
    NONE(LYRIC_SPLIT_RULE_NONE),
    TAB(LYRIC_SPLIT_RULE_TAB),
    SPACES(LYRIC_SPLIT_RULE_SPACES),
    CUSTOM(LYRIC_SPLIT_RULE_CUSTOM),
    SPACE_BOUNDARY(LYRIC_SPLIT_RULE_SPACE_BOUNDARY),
    SAME_TIME(LYRIC_SPLIT_RULE_SAME_TIME),
    UNTIMED_NEXT(LYRIC_SPLIT_RULE_UNTIMED_NEXT),
    ;

    companion object {
        fun fromStorageKey(value: String?): LyricSplitRule? =
            entries.firstOrNull { it.storageKey == value }
    }
}

/** Pure validation and normalization shared by the UI, builder and preferences. */
object LyricSplitRules {
    const val CUSTOM_SEPARATOR_REQUIRED_MESSAGE = "请输入分隔符。"
    const val FILL_SEPARATOR_LABEL = "填写分隔符"

    fun isSupported(storageKey: String?): Boolean =
        LyricSplitRule.fromStorageKey(storageKey) != null

    /** Unknown values fall back to the default 不拆分 rule. */
    fun normalizeRule(storageKey: String?): String =
        LyricSplitRule.fromStorageKey(storageKey)?.storageKey ?: LYRIC_SPLIT_RULE_NONE

    /**
     * Other rules always store null. CUSTOM keeps the exact literal input,
     * including any intentional whitespace, never trimmed.
     */
    fun storedSeparator(storageKey: String?, separator: String?): String? =
        if (normalizeRule(storageKey) == LYRIC_SPLIT_RULE_CUSTOM) separator else null

    /**
     * A recoverable rule error, or null when the rule and separator may rebuild
     * the preview and save. CUSTOM requires a nonblank literal separator.
     */
    fun validationError(storageKey: String?, separator: String?): String? {
        val rule = LyricSplitRule.fromStorageKey(storageKey)
            ?: return "不支持的拆分规则。"
        if (rule == LyricSplitRule.CUSTOM && separator.isNullOrEmpty()) {
            return CUSTOM_SEPARATOR_REQUIRED_MESSAGE
        }
        return null
    }
}
