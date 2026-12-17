package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.DEFAULT_LYRIC_VERSION_DISPLAY_NAME
import com.lyricautopsy.app.data.LyricVersionActivationResult
import com.lyricautopsy.app.data.LyricVersionDao
import com.lyricautopsy.app.data.LyricVersionSummaryRow
import com.lyricautopsy.app.data.TrackLyricStateDao
import com.lyricautopsy.app.model.SupportedLanguage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Ticket 18 · S4.02–04 · Stories 33–34, 46 · Database §§2, 5–6.
 *
 * One row in 歌词管理 for one lyric version owned by the open Song. Built from
 * aggregates over `lyric_versions`, `lyric_lines` and `track_lyric_state`;
 * full `lyric_version_sources` text is never read for the list.
 */
data class LyricVersionSummary(
    val versionUuid: String,
    /** Effective editable name: stored name, filename, then localized fallback. */
    val displayName: String,
    val fileName: String?,
    val primaryLanguage: String?,
    val isMixedLanguage: Boolean,
    val createdAt: Long,
    val lineCount: Int,
    val translatedLineCount: Int,
    val wordTimedLineCount: Int,
    val isActive: Boolean,
) {
    val hasWordTiming: Boolean get() = wordTimedLineCount > 0
}

/** Result of a trimmed, owner-scoped rename command. Never a silent success. */
sealed interface LyricVersionRenameOutcome {
    data class Renamed(val displayName: String) : LyricVersionRenameOutcome
    data class Rejected(val message: String) : LyricVersionRenameOutcome
}

const val LYRIC_VERSION_BLANK_NAME_ERROR = "请输入版本名称"
const val LYRIC_VERSION_RENAME_MISSING_ERROR =
    "未能保存名称：该歌词版本不存在或不属于这首歌"
const val LYRIC_VERSION_CURRENT_PROTECTED_MESSAGE = "当前版本受保护，请先切换"
const val LYRIC_VERSION_SOLE_PROTECTED_MESSAGE = "当前且唯一的歌词版本受保护，无法删除"

/**
 * Ticket 19 · S4.09 · Stories 27–28, 43–44 · Database §§5–6.
 *
 * Result of an explicit selection in 歌词管理. [Unchanged] is the valid
 * re-selection of the already active version; [Rejected] carries a
 * learner-facing explanation and never reports success.
 */
sealed interface LyricVersionSwitchOutcome {
    data class Switched(
        val versionUuid: String,
        val displayName: String,
    ) : LyricVersionSwitchOutcome

    data class Unchanged(
        val versionUuid: String,
        val displayName: String,
    ) : LyricVersionSwitchOutcome

    data class Rejected(val message: String) : LyricVersionSwitchOutcome
}

const val LYRIC_VERSION_SWITCH_STALE_ERROR = "未能切换：当前歌词版本已变化，请重试"
const val LYRIC_VERSION_SWITCH_MISSING_ERROR = "未能切换：所选歌词版本不存在或不属于这首歌"
const val LYRIC_VERSION_SWITCH_UNAVAILABLE_ERROR = "未能切换：歌词数据层不可用"
const val LYRIC_VERSION_SWITCH_FAILED_PREFIX = "切换失败："

/** S4.09 confirmation notice shown in 歌词管理 after a committed switch. */
fun lyricVersionSwitchedNotice(displayName: String): String = "已启用「$displayName」"

/** S4.02 hint under the version list: whole-song position is kept, practice stops. */
const val LYRIC_VERSION_SWITCH_HINT = "整曲进度保留，旧版练习已停止"

/**
 * Editable display name for a version (database guide §2): the trimmed stored
 * name when nonblank, otherwise the filename, otherwise the localized
 * fallback. A fallback is display-only and never written unless the learner
 * confirms a rename.
 */
fun lyricVersionDisplayName(displayName: String?, fileName: String?): String =
    displayName?.trim()?.takeIf { it.isNotEmpty() }
        ?: fileName?.trim()?.takeIf { it.isNotEmpty() }
        ?: DEFAULT_LYRIC_VERSION_DISPLAY_NAME

/** Language label plus the mixed-language indicator used across the app. */
fun lyricVersionLanguageLabel(primaryLanguage: String?, isMixedLanguage: Boolean): String {
    val tag = primaryLanguage?.trim().orEmpty()
    val base = when {
        tag.isEmpty() -> "未知（待检测）"
        else -> SupportedLanguage.fromTag(tag)?.displayName ?: tag
    }
    return if (isMixedLanguage) "$base · 混合语言" else base
}

/**
 * S4.02 row metadata: `英语 · 6 句 · 1 句有译文` and, when any line carries
 * stored word timing, ` · 逐词时间`.
 */
fun lyricVersionMetaLabel(summary: LyricVersionSummary): String = buildString {
    append(lyricVersionLanguageLabel(summary.primaryLanguage, summary.isMixedLanguage))
    append(" · ")
    append(summary.lineCount)
    append(" 句 · ")
    append(summary.translatedLineCount)
    append(" 句有译文")
    if (summary.hasWordTiming) append(" · 逐词时间")
}

/** Import date in the app's existing `yyyy-MM-dd HH:mm` timestamp format. */
fun lyricVersionImportDateLabel(
    createdAt: Long,
    timeZone: TimeZone = TimeZone.getDefault(),
    locale: Locale = Locale.getDefault(),
): String {
    val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm", locale)
    formatter.timeZone = timeZone
    return "${formatter.format(Date(createdAt))} 导入"
}

/**
 * Deletion protection wording for S4.03 (`删除版本` disabled). The current
 * version and the last remaining version can never be deleted; the guarded
 * deletion itself belongs to Ticket 22 and is not implemented here.
 */
fun lyricVersionDeleteProtectionMessage(
    version: LyricVersionSummary,
    versionCount: Int,
): String? = when {
    versionCount <= 1 -> LYRIC_VERSION_SOLE_PROTECTED_MESSAGE
    version.isActive -> LYRIC_VERSION_CURRENT_PROTECTED_MESSAGE
    else -> null
}

/** Trimmed editable name, or null when the trimmed input is blank. */
fun normalizeLyricVersionName(raw: String): String? =
    raw.trim().takeIf { it.isNotEmpty() }

/**
 * Ticket 18/19 read, rename and switch seam for 歌词管理. The screen observes
 * one Song's list and issues an owner-checked rename or a guarded switch for
 * the exact `(trackId, expectedActiveVersionUuid, versionUuid)` selection.
 * Adding, reparsing and guarded deletion belong to later tickets and are
 * intentionally absent.
 */
interface LyricVersionManagementSource {
    fun observeVersions(trackId: Long): Flow<List<LyricVersionSummary>>

    /**
     * Trim and persist a nonblank display name for exactly one owned version.
     * A DAO row count other than 1 is a rejection, never a silent success;
     * storage exceptions propagate so the caller reports the failure.
     */
    suspend fun renameVersion(
        trackId: Long,
        versionUuid: String,
        newName: String,
    ): LyricVersionRenameOutcome

    /**
     * Ticket 19 · Database §5 Activation: make [targetVersionUuid] the active
     * version only when the Song's recorded selection still equals
     * [expectedActiveVersionUuid] and the target is owned by this Song.
     * Re-selecting the active version may return [LyricVersionSwitchOutcome.Unchanged].
     * Storage failures propagate so the caller can report them and reload.
     */
    suspend fun switchVersion(
        trackId: Long,
        expectedActiveVersionUuid: String,
        targetVersionUuid: String,
    ): LyricVersionSwitchOutcome = LyricVersionSwitchOutcome.Rejected(
        LYRIC_VERSION_SWITCH_UNAVAILABLE_ERROR,
    )
}

/**
 * Room-backed implementation over the same database for list, rename and
 * guarded switch. Rename touches only `lyric_versions.displayName`; switch runs
 * [TrackLyricStateDao.activateFromSelection] in one transaction.
 */
class RoomLyricVersionManagementSource @Inject constructor(
    private val versionDao: LyricVersionDao,
    private val stateDao: TrackLyricStateDao,
) : LyricVersionManagementSource {
    override fun observeVersions(trackId: Long): Flow<List<LyricVersionSummary>> =
        versionDao.observeVersionSummaries(trackId).map { rows -> rows.map { it.toSummary() } }

    override suspend fun renameVersion(
        trackId: Long,
        versionUuid: String,
        newName: String,
    ): LyricVersionRenameOutcome {
        if (trackId <= 0L || versionUuid.isBlank()) {
            return LyricVersionRenameOutcome.Rejected(LYRIC_VERSION_RENAME_MISSING_ERROR)
        }
        val trimmed = normalizeLyricVersionName(newName)
            ?: return LyricVersionRenameOutcome.Rejected(LYRIC_VERSION_BLANK_NAME_ERROR)
        // Database guide §5: update exactly one row by owner and UUID. The
        // guarded columns (fileName, source, fingerprint, language, rule,
        // timestamps) are untouched by the DAO statement.
        val updated = versionDao.rename(trackId, versionUuid, trimmed)
        return if (updated == 1) {
            LyricVersionRenameOutcome.Renamed(trimmed)
        } else {
            LyricVersionRenameOutcome.Rejected(LYRIC_VERSION_RENAME_MISSING_ERROR)
        }
    }

    override suspend fun switchVersion(
        trackId: Long,
        expectedActiveVersionUuid: String,
        targetVersionUuid: String,
    ): LyricVersionSwitchOutcome {
        if (trackId <= 0L ||
            expectedActiveVersionUuid.isBlank() ||
            targetVersionUuid.isBlank()
        ) {
            return LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_MISSING_ERROR)
        }
        val result = stateDao.activateFromSelection(
            trackId = trackId,
            expectedActiveVersionUuid = expectedActiveVersionUuid,
            nextVersionUuid = targetVersionUuid,
        )
        return when (result) {
            LyricVersionActivationResult.SWITCHED,
            LyricVersionActivationResult.UNCHANGED,
            -> {
                val target = versionDao.versionFor(trackId, targetVersionUuid)
                    ?: return LyricVersionSwitchOutcome.Rejected(
                        LYRIC_VERSION_SWITCH_MISSING_ERROR,
                    )
                val name = lyricVersionDisplayName(target.displayName, target.fileName)
                if (result == LyricVersionActivationResult.SWITCHED) {
                    LyricVersionSwitchOutcome.Switched(target.versionUuid, name)
                } else {
                    LyricVersionSwitchOutcome.Unchanged(target.versionUuid, name)
                }
            }
            LyricVersionActivationResult.STALE_SELECTION ->
                LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_STALE_ERROR)
            LyricVersionActivationResult.TARGET_NOT_OWNED,
            LyricVersionActivationResult.MISSING_STATE,
            -> LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_MISSING_ERROR)
        }
    }
}

private fun LyricVersionSummaryRow.toSummary(): LyricVersionSummary = LyricVersionSummary(
    versionUuid = versionUuid,
    displayName = lyricVersionDisplayName(displayName, fileName),
    fileName = fileName,
    primaryLanguage = primaryLanguage,
    isMixedLanguage = isMixedLanguage,
    createdAt = createdAt,
    lineCount = lineCount,
    translatedLineCount = translatedLineCount,
    wordTimedLineCount = wordTimedLineCount,
    isActive = activeVersionUuid != null && activeVersionUuid == versionUuid,
)
