package com.lyricautopsy.app.library

import androidx.room.withTransaction
import com.lyricautopsy.app.data.DEFAULT_LYRIC_VERSION_DISPLAY_NAME
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_CUSTOM
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricVersionActivationResult
import com.lyricautopsy.app.data.LyricVersionDao
import com.lyricautopsy.app.data.LyricVersionEntity
import com.lyricautopsy.app.data.LyricVersionSourceDao
import com.lyricautopsy.app.data.LyricVersionSummaryRow
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.PendingLexemeExtractionEntity
import com.lyricautopsy.app.data.TrackLyricStateDao
import com.lyricautopsy.app.data.pendingRecognitionLanguages
import com.lyricautopsy.app.lyricimport.LyricsDigestRow
import com.lyricautopsy.app.lyricimport.ReviewedLyrics
import com.lyricautopsy.app.model.SupportedLanguage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers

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
const val LYRIC_VERSION_DELETE_STALE_ERROR = "未能删除：当前歌词版本已变化，请重试"
const val LYRIC_VERSION_DELETE_MISSING_ERROR = "未能删除：该歌词版本不存在或不属于这首歌"
const val LYRIC_VERSION_DELETE_FAILED_PREFIX = "删除失败："

sealed interface LyricVersionDeleteOutcome {
    data object Deleted : LyricVersionDeleteOutcome
    data class Rejected(val message: String) : LyricVersionDeleteOutcome
}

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
 * Ticket 20 · S2.07, S2.12–13, S4.07, S4.09–10 · Stories 31–32, 35, 38, 52
 * · Database §§4–5. Result of saving a reviewed lyrics-only addition.
 *
 * [Added] is a fresh version inserted together with its exact source, owned
 * lines and guarded activation in one transaction. [ReuseOffered] means a
 * verified exact match already exists and nothing was written or activated:
 * the learner decides. [Rejected] carries a learner-facing explanation.
 */
sealed interface LyricVersionAddOutcome {
    data class Added(
        val versionUuid: String,
        val displayName: String,
    ) : LyricVersionAddOutcome

    data class ReuseOffered(
        val versionUuid: String,
        val displayName: String,
    ) : LyricVersionAddOutcome

    data class Rejected(val message: String) : LyricVersionAddOutcome
}

const val LYRIC_VERSION_ADD_STALE_ERROR = "未能保存：当前歌词版本已变化，请返回歌词管理重试"
const val LYRIC_VERSION_ADD_MISSING_ERROR = "未能保存：所选歌曲或歌词数据不存在"
const val LYRIC_VERSION_ADD_UNAVAILABLE_ERROR = "未能保存：歌词数据层不可用"
const val LYRIC_VERSION_ADD_FAILED_PREFIX = "保存失败："

/** Exact-match dialog wording shared by the UI and its tests (S4.08 duplicate). */
const val LYRIC_VERSION_REUSE_TITLE = "已有相同歌词"
const val LYRIC_VERSION_REUSE_CONFIRM = "使用已有版本"
fun lyricVersionReuseMessage(displayName: String): String =
    "原文、译文和拆分结果与「$displayName」一致。"

/** S4.07/S4.10 entry and picker framing for adding lyrics to an existing Song. */
const val ADD_LYRICS_TITLE = "导入歌词"
fun addLyricsHeading(songTitle: String): String = "为 $songTitle 添加歌词"
const val ADD_LYRICS_KEEP_CURRENT_HINT = "保留当前版本，保存后启用新版本。"
const val SAVE_AND_ACTIVATE_LABEL = "保存并启用"

/**
 * Ticket 18/19/20 read, rename, switch and add seam for 歌词管理. The screen
 * observes one Song's list and issues an owner-checked rename, a guarded
 * switch for the exact `(trackId, expectedActiveVersionUuid, versionUuid)`
 * selection, or a lyrics-only addition for the same existing Song. Reparse
 * and guarded deletion belong to later tickets and are intentionally absent.
 */
interface LyricVersionManagementSource {
    fun observeVersions(trackId: Long): Flow<List<LyricVersionSummary>>

    /** Checks every owned version, including inactive versions, using exact source and output. */
    suspend fun verifiedVersionMatch(trackId: Long, reviewed: ReviewedLyrics): LyricVersionAddOutcome? = null

    /** Reparse input is scoped to an explicitly selected owned version. */
    suspend fun reparseSource(trackId: Long, versionUuid: String): ReparseLyricSource? = null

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

    suspend fun deleteVersion(
        trackId: Long,
        expectedActiveVersionUuid: String,
        targetVersionUuid: String,
    ): LyricVersionDeleteOutcome = LyricVersionDeleteOutcome.Rejected(LYRIC_VERSION_DELETE_MISSING_ERROR)

    /**
     * Ticket 20 · Database §4–5 Add: compare [reviewed]'s `lyrics-v1` digest
     * against every version of this Song (including inactive ones), verify
     * the stored exact source, owned output and confirmed language before
     * treating a version as an exact match, and only otherwise insert a fresh
     * version + source + owned lines and activate it through the guarded
     * Ticket 19 operation inside one Room transaction. The pre-check outside
     * the transaction may return [LyricVersionAddOutcome.ReuseOffered]; the
     * transaction rechecks ownership, the expected selection and the match.
     * Never creates a Song or media row. Default rejects without a Room source.
     */
    suspend fun addVersion(
        trackId: Long,
        expectedActiveVersionUuid: String,
        reviewed: ReviewedLyrics,
    ): LyricVersionAddOutcome = LyricVersionAddOutcome.Rejected(
        LYRIC_VERSION_ADD_UNAVAILABLE_ERROR,
    )

    suspend fun addVersionGuarded(
        trackId: Long,
        expectedActiveVersionUuid: String,
        reviewed: ReviewedLyrics,
        expectedCandidates: List<com.lyricautopsy.app.data.ImportCandidateSnapshot>,
    ): LyricVersionAddOutcome = addVersion(trackId, expectedActiveVersionUuid, reviewed)

    /** Same add contract, with an explicit reparse source identity snapshot. */
    suspend fun reparseVersion(
        trackId: Long,
        expectedActiveVersionUuid: String,
        sourceSnapshot: ReparseLyricSource,
        reviewed: ReviewedLyrics,
    ): LyricVersionAddOutcome = addVersion(trackId, expectedActiveVersionUuid, reviewed)
}

data class ReparseLyricSource(
    val versionUuid: String,
    val fileName: String?,
    val sourceText: String?,
    val splitRule: String,
    val separator: String?,
    val primaryLanguage: String?,
    val isMixedLanguage: Boolean,
)

/**
 * Room-backed implementation over the same database for list, rename, guarded
 * switch and Ticket 20 add-version. Rename touches only
 * `lyric_versions.displayName`; switch runs
 * [TrackLyricStateDao.activateFromSelection] in one transaction; add-version
 * uses one `withTransaction` across the version/source/line/state DAOs.
 */
class RoomLyricVersionManagementSource @Inject constructor(
    private val versionDao: LyricVersionDao,
    private val stateDao: TrackLyricStateDao,
    /**
     * Ticket 20: the same Room database for the single add-version
     * transaction. Optional only so existing two-DAO test doubles still
     * construct; Hilt supplies the singleton database in production.
     */
    private val database: LyricAutopsyDatabase? = null,
) : LyricVersionManagementSource {
    override suspend fun verifiedVersionMatch(
        trackId: Long,
        reviewed: ReviewedLyrics,
    ): LyricVersionAddOutcome? {
        val db = database ?: return null
        return findVerifiedMatch(db, trackId, reviewed)?.let { match ->
            LyricVersionAddOutcome.ReuseOffered(
                versionUuid = match.versionUuid,
                displayName = lyricVersionDisplayName(match.displayName, match.fileName),
            )
        }
    }
    override suspend fun reparseSource(trackId: Long, versionUuid: String): ReparseLyricSource? {
        if (trackId <= 0L || versionUuid.isBlank()) return null
        val db = database ?: return null
        val version = versionDao.versionFor(trackId, versionUuid) ?: return null
        val source = db.lyricVersionSourceDao().readSource(versionUuid)
        require(source == null || source.isNotBlank()) { "Stored lyric source is empty or unreadable" }
        return ReparseLyricSource(versionUuid, version.fileName, source, version.splitRule,
            version.separator, version.primaryLanguage, version.isMixedLanguage)
    }
    override fun observeVersions(trackId: Long): Flow<List<LyricVersionSummary>> =
        combine(
            versionDao.observeVersionSummaries(trackId),
            versionDao.observeTimingLines(trackId).map { lines ->
                lines.asSequence()
                    .filter { EnhancedLrcWordTimingSource.timingsFor(it).isNotEmpty() }
                    .groupingBy { it.versionUuid }
                    .eachCount()
            }.flowOn(Dispatchers.Default),
        ) { rows, lines ->
            rows.map { it.toSummary(lines[it.versionUuid] ?: 0) }
        }.flowOn(Dispatchers.Default)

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

    override suspend fun deleteVersion(
        trackId: Long,
        expectedActiveVersionUuid: String,
        targetVersionUuid: String,
    ): LyricVersionDeleteOutcome {
        val db = database ?: return LyricVersionDeleteOutcome.Rejected(LYRIC_VERSION_DELETE_MISSING_ERROR)
        if (trackId <= 0L || expectedActiveVersionUuid.isBlank() || targetVersionUuid.isBlank() ||
            targetVersionUuid == expectedActiveVersionUuid
        ) return LyricVersionDeleteOutcome.Rejected(LYRIC_VERSION_DELETE_MISSING_ERROR)
        return db.withTransaction {
            val owner = versionDao.trackExternalUuid(trackId)
                ?: return@withTransaction LyricVersionDeleteOutcome.Rejected(LYRIC_VERSION_DELETE_MISSING_ERROR)
            val state = stateDao.stateFor(trackId)
                ?: return@withTransaction LyricVersionDeleteOutcome.Rejected(LYRIC_VERSION_DELETE_MISSING_ERROR)
            if (state.activeVersionUuid != expectedActiveVersionUuid) {
                return@withTransaction LyricVersionDeleteOutcome.Rejected(LYRIC_VERSION_DELETE_STALE_ERROR)
            }
            if (versionDao.versionFor(trackId, targetVersionUuid) == null || versionDao.countForTrack(trackId) <= 1) {
                return@withTransaction LyricVersionDeleteOutcome.Rejected(LYRIC_VERSION_DELETE_MISSING_ERROR)
            }
            db.userContentDao().deleteHiddenGrammarPointsForVersion(owner, targetVersionUuid)
            db.grammarPackDao().deletePackForVersion(owner, targetVersionUuid)
            check(versionDao.deleteInactive(trackId, targetVersionUuid) == 1) {
                "Inactive version changed while deleting $targetVersionUuid"
            }
            LyricVersionDeleteOutcome.Deleted
        }
    }

    override suspend fun addVersion(
        trackId: Long,
        expectedActiveVersionUuid: String,
        reviewed: ReviewedLyrics,
    ): LyricVersionAddOutcome = addVersionInternal(trackId, expectedActiveVersionUuid, reviewed, null)

    override suspend fun addVersionGuarded(
        trackId: Long,
        expectedActiveVersionUuid: String,
        reviewed: ReviewedLyrics,
        expectedCandidates: List<com.lyricautopsy.app.data.ImportCandidateSnapshot>,
    ): LyricVersionAddOutcome = addVersionInternal(trackId, expectedActiveVersionUuid, reviewed, null, expectedCandidates)

    private suspend fun addVersionInternal(
        trackId: Long,
        expectedActiveVersionUuid: String,
        reviewed: ReviewedLyrics,
        reparseSnapshot: ReparseLyricSource?,
        expectedCandidates: List<com.lyricautopsy.app.data.ImportCandidateSnapshot>? = null,
    ): LyricVersionAddOutcome {
        val db = database
            ?: return LyricVersionAddOutcome.Rejected(LYRIC_VERSION_ADD_UNAVAILABLE_ERROR)
        if (trackId <= 0L || expectedActiveVersionUuid.isBlank()) {
            return LyricVersionAddOutcome.Rejected(LYRIC_VERSION_ADD_MISSING_ERROR)
        }
        // Compare outside any write first: probes and comparison never hold a
        // transaction. Ownership, expected selection and the §4 digest scan
        // all happen before a single row can be written.
        if (versionDao.trackExternalUuid(trackId) == null) {
            return LyricVersionAddOutcome.Rejected(LYRIC_VERSION_ADD_MISSING_ERROR)
        }
        val state = stateDao.stateFor(trackId)
            ?: return LyricVersionAddOutcome.Rejected(LYRIC_VERSION_ADD_MISSING_ERROR)
        if (state.activeVersionUuid != expectedActiveVersionUuid) {
            return LyricVersionAddOutcome.Rejected(LYRIC_VERSION_ADD_STALE_ERROR)
        }
        if (reparseSnapshot != null) {
            val selected = versionDao.versionFor(trackId, reparseSnapshot.versionUuid)
                ?: return LyricVersionAddOutcome.Rejected(LYRIC_VERSION_ADD_MISSING_ERROR)
            if (selected.trackId != trackId ||
                db.lyricVersionSourceDao().readSource(reparseSnapshot.versionUuid) != reparseSnapshot.sourceText
            ) return LyricVersionAddOutcome.Rejected(LYRIC_VERSION_ADD_STALE_ERROR)
        }
        findVerifiedMatch(db, trackId, reviewed)?.let { match ->
            return LyricVersionAddOutcome.ReuseOffered(
                versionUuid = match.versionUuid,
                displayName = lyricVersionDisplayName(match.displayName, match.fileName),
            )
        }
        return db.withTransaction {
            if (expectedCandidates != null && db.trackDao().importCandidateSnapshots() != expectedCandidates) {
                return@withTransaction LyricVersionAddOutcome.Rejected(LYRIC_VERSION_ADD_STALE_ERROR)
            }
            // One transaction: recheck owner, expected active selection and the
            // all-versions comparison, then insert version, exact source and
            // owned lines and activate through Ticket 19's guarded operation.
            val songUuid = versionDao.trackExternalUuid(trackId)
                ?: return@withTransaction LyricVersionAddOutcome.Rejected(
                    LYRIC_VERSION_ADD_MISSING_ERROR,
                )
            val current = stateDao.stateFor(trackId)
                ?: return@withTransaction LyricVersionAddOutcome.Rejected(
                    LYRIC_VERSION_ADD_MISSING_ERROR,
                )
            if (reparseSnapshot != null) {
                val selected = versionDao.versionFor(trackId, reparseSnapshot.versionUuid)
                    ?: return@withTransaction LyricVersionAddOutcome.Rejected(LYRIC_VERSION_ADD_MISSING_ERROR)
                val expectedBytes = reparseSnapshot.sourceText?.toByteArray(Charsets.UTF_8)?.size?.toLong()
                val currentBytes = db.lyricVersionSourceDao().sourceByteLength(reparseSnapshot.versionUuid)
                if (selected.trackId != trackId || currentBytes != expectedBytes) {
                    return@withTransaction LyricVersionAddOutcome.Rejected(LYRIC_VERSION_ADD_STALE_ERROR)
                }
            }
            if (current.activeVersionUuid != expectedActiveVersionUuid) {
                return@withTransaction LyricVersionAddOutcome.Rejected(
                    LYRIC_VERSION_ADD_STALE_ERROR,
                )
            }
            findVerifiedMatch(db, trackId, reviewed)?.let { match ->
                return@withTransaction LyricVersionAddOutcome.ReuseOffered(
                    versionUuid = match.versionUuid,
                    displayName = lyricVersionDisplayName(match.displayName, match.fileName),
                )
            }
            var versionUuid = UUID.randomUUID().toString()
            while (versionUuid == songUuid) {
                versionUuid = UUID.randomUUID().toString()
            }
            val now = System.currentTimeMillis()
            val rawFileName = reviewed.lyricsFileName?.takeIf { it.isNotBlank() }
            val version = LyricVersionEntity(
                versionUuid = versionUuid,
                trackId = trackId,
                displayName = rawFileName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: DEFAULT_LYRIC_VERSION_DISPLAY_NAME,
                fileName = rawFileName,
                primaryLanguage = normalizedLyricLanguage(reviewed.primaryLanguage),
                isMixedLanguage = reviewed.isMixedLanguage,
                splitRule = reviewed.splitRule,
                separator = if (reviewed.splitRule == LYRIC_SPLIT_RULE_CUSTOM) {
                    reviewed.separator?.takeIf { it.isNotEmpty() }
                } else {
                    null
                },
                contentFingerprint = reviewed.contentFingerprint,
                createdAt = now,
            )
            val trackDao = db.trackDao()
            trackDao.insertLyricVersion(version)
            // Exact decoded source through the byte bind used by first import
            // (preserves a leading BOM and original newlines verbatim).
            db.lyricVersionSourceDao().insertBytes(
                versionUuid = versionUuid,
                sourceBytes = reviewed.sourceText.toByteArray(Charsets.UTF_8),
            )
            val lines = LyricLineImportMapper.from(
                reviewed = reviewed,
                durationMs = trackDao.trackDurationMsFor(trackId),
                versionUuid = versionUuid,
            )
            trackDao.insertLyricLinesForVersion(trackId, versionUuid, lines)
            // Ticket 02: a new or reparsed Lyric version owns its own initial
            // recognition work, scheduled atomically with its confirmed lines.
            val pendingLanguages = pendingRecognitionLanguages(lines)
            if (pendingLanguages.isNotEmpty()) {
                trackDao.insertPendingExtractions(
                    pendingLanguages.map { language ->
                        PendingLexemeExtractionEntity(
                            versionUuid = versionUuid,
                            language = language,
                        )
                    },
                )
            }
            // Ticket 19's guarded activation: checks the expected selection,
            // owned target and updates state + both language projection fields.
            val activation = stateDao.activateFromSelection(
                trackId = trackId,
                expectedActiveVersionUuid = expectedActiveVersionUuid,
                nextVersionUuid = versionUuid,
            )
            check(activation == LyricVersionActivationResult.SWITCHED) {
                "Song $trackId could not activate new version $versionUuid: $activation"
            }
            check(stateDao.activeVersionUuid(trackId) == versionUuid) {
                "Song $trackId did not switch to new version $versionUuid"
            }
            LyricVersionAddOutcome.Added(
                versionUuid = versionUuid,
                displayName = lyricVersionDisplayName(version.displayName, version.fileName),
            )
        }
    }

    override suspend fun reparseVersion(
        trackId: Long,
        expectedActiveVersionUuid: String,
        sourceSnapshot: ReparseLyricSource,
        reviewed: ReviewedLyrics,
    ): LyricVersionAddOutcome = addVersionInternal(
        trackId, expectedActiveVersionUuid, reviewed, sourceSnapshot,
    )

    /**
     * Database §4: scan all versions of this Song (including inactive ones)
     * whose stored `lyrics-v1` digest equals the reviewed digest. A null
     * digest is unknown legacy identity and is never a verified match. Each
     * candidate is confirmed by its stored exact source, stored output and
     * confirmed language before being offered for reuse.
     */
    private suspend fun findVerifiedMatch(
        db: LyricAutopsyDatabase,
        trackId: Long,
        reviewed: ReviewedLyrics,
    ): LyricVersionEntity? {
        val candidateUuids = versionDao.versionUuidsWithFingerprint(
            trackId,
            reviewed.contentFingerprint,
        )
        if (candidateUuids.isEmpty()) return null
        val sourceDao = db.lyricVersionSourceDao()
        val lineDao = db.lexemeDao()
        for (uuid in candidateUuids) {
            val version = versionDao.versionFor(trackId, uuid) ?: continue
            if (version.contentFingerprint != reviewed.contentFingerprint) continue
            if (!verifiedContentMatch(sourceDao, lineDao, trackId, version, reviewed)) continue
            return version
        }
        return null
    }

    private suspend fun verifiedContentMatch(
        sourceDao: LyricVersionSourceDao,
        lineDao: LexemeDao,
        trackId: Long,
        version: LyricVersionEntity,
        reviewed: ReviewedLyrics,
    ): Boolean {
        // Confirmed language choices are part of what is reused: the same
        // digest with a corrected language creates a distinct version.
        if (normalizedLyricLanguage(version.primaryLanguage) !=
            normalizedLyricLanguage(reviewed.primaryLanguage)
        ) {
            return false
        }
        if (version.isMixedLanguage != reviewed.isMixedLanguage) return false
        // The complete stored source must equal the reviewed source exactly;
        // the digest alone normalizes BOM/newlines, so verify bytes as well.
        val storedSource = sourceDao.sourceFor(version.versionUuid) ?: return false
        if (storedSource != reviewed.sourceText) return false
        // The version's own ordered lines must equal the reviewed rows.
        val storedLines = lineDao.lyricLinesForVersion(trackId, version.versionUuid)
        if (storedLines.size != reviewed.rows.size) return false
        val storedRows = storedLines.map { line ->
            LyricsDigestRow(
                startTimeMs = line.startTimeMs,
                explicitEndTimeMs = line.rawEndTimeMs,
                normalizedOriginal = line.normalizedText,
                translationText = line.translationText,
                originalInlineTimingMs = LyricLineImportMapper
                    .deserializeInlineTimingMs(line.inlineTimingMs),
                reliableSpans = LyricLineImportMapper
                    .deserializeInlineRangesJson(line.inlineRangesJson)
                    .orEmpty(),
            )
        }
        reviewed.rows.forEachIndexed { index, row ->
            if (storedRows[index] != row.toDigestRow()) return false
        }
        // The reviewed digest was calculated when the preview was built.
        // It narrows candidates; exact source, ordered output and language
        // checks above decide whether content can be reused.
        return true
    }
}

private fun normalizedLyricLanguage(tag: String?): String? =
    tag?.trim()?.takeIf { it.isNotEmpty() }

private fun LyricVersionSummaryRow.toSummary(usableWordTimedLineCount: Int): LyricVersionSummary = LyricVersionSummary(
    versionUuid = versionUuid,
    displayName = lyricVersionDisplayName(displayName, fileName),
    fileName = fileName,
    primaryLanguage = primaryLanguage,
    isMixedLanguage = isMixedLanguage,
    createdAt = createdAt,
    lineCount = lineCount,
    translatedLineCount = translatedLineCount,
    wordTimedLineCount = usableWordTimedLineCount,
    isActive = activeVersionUuid != null && activeVersionUuid == versionUuid,
)
