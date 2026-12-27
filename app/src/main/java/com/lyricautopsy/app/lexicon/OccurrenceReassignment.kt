package com.lyricautopsy.app.lexicon

import androidx.room.withTransaction
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.OccurrenceReassignmentRow
import com.lyricautopsy.app.library.SongDisplayName
import kotlinx.coroutines.CancellationException

/** Portable identity of one lyric occurrence: song, version, line and half-open UTF-16 range. */
data class OccurrencePosition(
    val trackId: Long,
    val versionUuid: String,
    val lyricLineId: Long,
    val lineKey: String,
    val utf16Start: Int,
    val utf16End: Int,
    val surface: String,
)

/** One same-language, same-headword lexeme offered as a reassignment or default target. */
data class ReassignmentPeer(
    val lexemeId: Long,
    val externalUuid: String,
    val displayForm: String,
    val normalizedForm: String,
    val language: String,
    val reading: String?,
    val ipa: String?,
    val meaning: String?,
    val learnerCreated: Boolean,
    val isRecognitionDefault: Boolean,
) {
    val effectiveReading: String? get() = reading ?: ipa
}

/** One occurrence of the same headword in the previewed line, selectable as its own target. */
data class OccurrenceTarget(
    val occurrenceId: Long,
    val lexemeId: Long,
    val lyricLineId: Long,
    val lineKey: String,
    val lineOrder: Int,
    val lineText: String,
    val utf16Start: Int,
    val utf16End: Int,
    val surface: String,
    val language: String,
    val normalizedForm: String,
    val currentReading: String?,
    val currentMeaning: String?,
    val manuallyAssigned: Boolean,
)

/** Read-only snapshot shown before any reassignment write; cancel writes nothing. */
data class OccurrenceReassignmentPreview(
    val occurrenceId: Long,
    val position: OccurrencePosition,
    val songTitle: String,
    val lineOrder: Int,
    val lineText: String,
    val translationText: String? = null,
    val language: String,
    val normalizedForm: String,
    val current: ReassignmentPeer,
    val manuallyAssigned: Boolean,
    /** Same-language, same-headword peers excluding [current], in deterministic order. */
    val peers: List<ReassignmentPeer>,
    val currentDefaultLexemeId: Long,
    val currentDefaultExternalUuid: String,
    val occurrenceTargets: List<OccurrenceTarget>,
) {
    /** Every lexeme in the group, including [current]; never used to pick a peer silently. */
    val allGroupPeers: List<ReassignmentPeer>
        get() = (peers + current).sortedWith(
            compareBy({ it.effectiveReading.orEmpty() }, { it.displayForm }, { it.externalUuid }),
        )

    val currentDefaultPeer: ReassignmentPeer
        get() = allGroupPeers.firstOrNull { it.lexemeId == currentDefaultLexemeId } ?: current
}

/** Pure position, surface, peer and default-transfer rules shared by repository and tests. */
object OccurrenceReassignmentPolicy {
    /**
     * Half-open UTF-16 substring of the displayed normalized line text. Kotlin
     * `String` offsets count a supplementary character as two code units, which
     * is exactly what stored occurrence ranges use. Invalid ranges return null.
     */
    fun surfaceAt(lineText: String, utf16Start: Int, utf16End: Int): String? {
        if (utf16Start < 0 || utf16End <= utf16Start || utf16End > lineText.length) return null
        return lineText.substring(utf16Start, utf16End)
    }

    fun verifySurface(lineText: String, utf16Start: Int, utf16End: Int, surface: String): Boolean =
        surfaceAt(lineText, utf16Start, utf16End) == surface

    /**
     * Only peers sharing the exact language and normalized headword are eligible;
     * the current lexeme is never offered to itself. Order is deterministic by
     * reading/display/UUID, never by local row order.
     */
    fun eligiblePeers(peers: List<LexemeEntity>, current: LexemeEntity): List<LexemeEntity> =
        peers.asSequence()
            .filter { peer ->
                peer.lexemeId != current.lexemeId &&
                    peer.language == current.language &&
                    peer.normalizedForm == current.normalizedForm
            }
            .sortedWith(
                compareBy(
                    { (it.reading ?: it.ipa).orEmpty() },
                    { it.displayForm },
                    { it.externalUuid },
                ),
            )
            .toList()

    sealed interface DefaultTransferValidation {
        data object Valid : DefaultTransferValidation
        data class Invalid(val reason: String) : DefaultTransferValidation
    }

    /**
     * Validates one default transfer against the live group and the expected
     * current default UUID. Exactly one default must already exist and no
     * invalid marker may be present.
     */
    fun validateDefaultTransfer(
        group: List<LexemeEntity>,
        expectedCurrentExternalUuid: String,
        targetLexemeId: Long,
    ): DefaultTransferValidation {
        if (group.isEmpty()) {
            return DefaultTransferValidation.Invalid("同名词条组不存在，请重新预览。")
        }
        if (group.map { it.language to it.normalizedForm }.distinct().size != 1) {
            return DefaultTransferValidation.Invalid("词条不属于同一语言与词头，无法更改默认。")
        }
        val invalidMarkers = group.filter {
            it.recognitionDefault != null && it.recognitionDefault != 1
        }
        val defaults = group.filter { it.recognitionDefault == 1 }
        if (invalidMarkers.isNotEmpty() || defaults.size != 1) {
            return DefaultTransferValidation.Invalid("同名词条组缺少唯一的默认词条，请重新预览。")
        }
        val current = defaults.single()
        if (current.externalUuid != expectedCurrentExternalUuid) {
            return DefaultTransferValidation.Invalid("当前默认词条已变化，请重新预览。")
        }
        val target = group.firstOrNull { it.lexemeId == targetLexemeId }
            ?: return DefaultTransferValidation.Invalid("所选词条不在同名词条组中。")
        if (target.lexemeId == current.lexemeId) {
            return DefaultTransferValidation.Invalid("所选词条已经是当前默认。")
        }
        return DefaultTransferValidation.Valid
    }

    fun peerOf(entity: LexemeEntity): ReassignmentPeer = ReassignmentPeer(
        lexemeId = entity.lexemeId,
        externalUuid = entity.externalUuid,
        displayForm = entity.displayForm,
        normalizedForm = entity.normalizedForm,
        language = entity.language,
        reading = entity.reading,
        ipa = entity.ipa,
        meaning = entity.baseMeaning,
        learnerCreated = entity.learnerCreated,
        isRecognitionDefault = entity.recognitionDefault == 1,
    )
}

sealed interface OccurrenceReassignmentPreviewOutcome {
    data class Ready(val preview: OccurrenceReassignmentPreview) : OccurrenceReassignmentPreviewOutcome

    /** Stale, missing, ambiguous or legacy-collision target; nothing was written. */
    data class Rejected(val message: String) : OccurrenceReassignmentPreviewOutcome

    data class Unavailable(val message: String) : OccurrenceReassignmentPreviewOutcome
}

sealed interface OccurrenceReassignmentApplyOutcome {
    data class Applied(val occurrenceId: Long, val toLexemeId: Long) : OccurrenceReassignmentApplyOutcome

    /** The live library no longer matches the preview; nothing was written. */
    data class Stale(val message: String) : OccurrenceReassignmentApplyOutcome

    data class Failed(val message: String) : OccurrenceReassignmentApplyOutcome
}

sealed interface RecognitionDefaultOutcome {
    data class Applied(
        val language: String,
        val normalizedForm: String,
        val previousLexemeId: Long,
        val newLexemeId: Long,
    ) : RecognitionDefaultOutcome

    /** Expected current default or target changed; nothing was written. */
    data class Stale(val message: String) : RecognitionDefaultOutcome

    data class Failed(val message: String) : RecognitionDefaultOutcome
}

/**
 * Lyric recognition contract for Ticket 08: preview one occurrence's
 * reassignment, apply only the confirmed preview, and transfer the recognition
 * default separately. Every write is one transaction; cancel writes nothing.
 */
interface OccurrenceReassignmentRepository {
    suspend fun preview(
        trackId: Long,
        versionUuid: String?,
        occurrenceId: Long,
    ): OccurrenceReassignmentPreviewOutcome

    suspend fun apply(
        preview: OccurrenceReassignmentPreview,
        targetLexemeId: Long,
    ): OccurrenceReassignmentApplyOutcome

    suspend fun changeRecognitionDefault(
        language: String,
        normalizedForm: String,
        expectedCurrentExternalUuid: String,
        targetLexemeId: Long,
    ): RecognitionDefaultOutcome
}

/** Room-backed implementation over the shared v16 database. */
class RoomOccurrenceReassignmentRepository(
    private val database: LyricAutopsyDatabase,
) : OccurrenceReassignmentRepository {
    private val lexemeDao get() = database.lexemeDao()
    private val reassignmentDao get() = database.occurrenceReassignmentDao()

    override suspend fun preview(
        trackId: Long,
        versionUuid: String?,
        occurrenceId: Long,
    ): OccurrenceReassignmentPreviewOutcome {
        if (trackId <= 0L || occurrenceId <= 0L) {
            return OccurrenceReassignmentPreviewOutcome.Rejected("找不到该歌词位置。")
        }
        if (versionUuid.isNullOrBlank()) {
            return OccurrenceReassignmentPreviewOutcome.Rejected("当前歌词版本不可用，无法预览。")
        }
        return try {
            database.withTransaction {
                val row = reassignmentDao.occurrenceRow(occurrenceId)
                    ?: return@withTransaction OccurrenceReassignmentPreviewOutcome.Rejected(
                        "找不到该歌词位置，请重新打开。",
                    )
                if (row.trackId != trackId || row.versionUuid != versionUuid) {
                    return@withTransaction OccurrenceReassignmentPreviewOutcome.Rejected(
                        "歌词版本已切换或位置不属于当前歌曲，请重新打开。",
                    )
                }
                if (!lexemeDao.isVersionActive(trackId, versionUuid)) {
                    return@withTransaction OccurrenceReassignmentPreviewOutcome.Rejected(
                        "当前歌词版本已切换，请重新打开。",
                    )
                }
                if (!OccurrenceReassignmentPolicy.verifySurface(
                        row.lineText,
                        row.utf16Start,
                        row.utf16End,
                        row.surface,
                    )
                ) {
                    return@withTransaction OccurrenceReassignmentPreviewOutcome.Rejected(
                        "歌词原句或词条位置已变化，请重新打开。",
                    )
                }
                if (row.legacySpanSlot != 0L ||
                    lexemeDao.spanHasLegacySlot(row.lyricLineId, row.utf16Start, row.utf16End)
                ) {
                    return@withTransaction OccurrenceReassignmentPreviewOutcome.Rejected(
                        "该歌词位置存在旧版重叠记录，暂不能更换关联。",
                    )
                }
                val spanRows = lexemeDao.occurrencesAtSpan(
                    row.lyricLineId,
                    row.utf16Start,
                    row.utf16End,
                )
                if (spanRows.size != 1 || spanRows.single().occurrenceId != row.occurrenceId) {
                    return@withTransaction OccurrenceReassignmentPreviewOutcome.Rejected(
                        "该歌词位置存在多条记录，无法确定要更换的关联。",
                    )
                }
                val current = lexemeDao.lexemeById(row.lexemeId)
                    ?: return@withTransaction OccurrenceReassignmentPreviewOutcome.Rejected(
                        "当前关联词条已不存在，请重新打开。",
                    )
                val group = lexemeDao.lexemesForHeadword(current.language, current.normalizedForm)
                val designated = lexemeDao.findDesignatedLexeme(
                    current.language,
                    current.normalizedForm,
                )
                    ?: return@withTransaction OccurrenceReassignmentPreviewOutcome.Rejected(
                        "同名词条组缺少默认词条，无法预览更换关联。",
                    )
                val peers = OccurrenceReassignmentPolicy.eligiblePeers(group, current)
                    .map(OccurrenceReassignmentPolicy::peerOf)
                val targets = reassignmentDao.lineOccurrenceRowsForHeadword(
                    row.lyricLineId,
                    row.language,
                    row.normalizedForm,
                ).map { target ->
                    OccurrenceTarget(
                        occurrenceId = target.occurrenceId,
                        lexemeId = target.lexemeId,
                        lyricLineId = target.lyricLineId,
                        lineKey = target.lineKey,
                        lineOrder = target.lineOrder,
                        lineText = target.lineText,
                        utf16Start = target.utf16Start,
                        utf16End = target.utf16End,
                        surface = target.surface,
                        language = target.language,
                        normalizedForm = target.normalizedForm,
                        currentReading = target.reading ?: target.ipa,
                        currentMeaning = target.baseMeaning,
                        manuallyAssigned = target.manuallyAssigned,
                    )
                }
                OccurrenceReassignmentPreviewOutcome.Ready(
                    OccurrenceReassignmentPreview(
                        occurrenceId = row.occurrenceId,
                        position = OccurrencePosition(
                            trackId = row.trackId,
                            versionUuid = row.versionUuid,
                            lyricLineId = row.lyricLineId,
                            lineKey = row.lineKey,
                            utf16Start = row.utf16Start,
                            utf16End = row.utf16End,
                            surface = row.surface,
                        ),
                        songTitle = SongDisplayName.title(row.trackTitle),
                        lineOrder = row.lineOrder,
                        lineText = row.lineText,
                        translationText = row.lineTranslation,
                        language = current.language,
                        normalizedForm = current.normalizedForm,
                        current = OccurrenceReassignmentPolicy.peerOf(current),
                        manuallyAssigned = row.manuallyAssigned,
                        peers = peers,
                        currentDefaultLexemeId = designated.lexemeId,
                        currentDefaultExternalUuid = designated.externalUuid,
                        occurrenceTargets = targets,
                    ),
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            OccurrenceReassignmentPreviewOutcome.Unavailable(
                "无法读取更换关联预览：${error.message ?: "本机数据不可用"}",
            )
        }
    }

    override suspend fun apply(
        preview: OccurrenceReassignmentPreview,
        targetLexemeId: Long,
    ): OccurrenceReassignmentApplyOutcome {
        return try {
            database.withTransaction {
                val position = preview.position
                if (position.versionUuid.isBlank() ||
                    !lexemeDao.isVersionActive(position.trackId, position.versionUuid)
                ) {
                    return@withTransaction OccurrenceReassignmentApplyOutcome.Stale(
                        "当前歌词版本已切换，此预览已失效，未修改任何内容。",
                    )
                }
                val row = reassignmentDao.occurrenceRow(preview.occurrenceId)
                if (row == null) {
                    return@withTransaction OccurrenceReassignmentApplyOutcome.Stale(
                        "该歌词位置已不存在，此预览已失效，未修改任何内容。",
                    )
                }
                if (row.trackId != position.trackId ||
                    row.versionUuid != position.versionUuid ||
                    row.lyricLineId != position.lyricLineId ||
                    row.lineKey != position.lineKey ||
                    row.utf16Start != position.utf16Start ||
                    row.utf16End != position.utf16End
                ) {
                    return@withTransaction OccurrenceReassignmentApplyOutcome.Stale(
                        "该歌词位置已变化，此预览已失效，未修改任何内容。",
                    )
                }
                if (row.surface != position.surface ||
                    !OccurrenceReassignmentPolicy.verifySurface(
                        row.lineText,
                        row.utf16Start,
                        row.utf16End,
                        row.surface,
                    )
                ) {
                    return@withTransaction OccurrenceReassignmentApplyOutcome.Stale(
                        "歌词原句或词条表面已变化，此预览已失效，未修改任何内容。",
                    )
                }
                if (row.lexemeId != preview.current.lexemeId) {
                    return@withTransaction OccurrenceReassignmentApplyOutcome.Stale(
                        "该位置的关联词条已变化，此预览已失效，未修改任何内容。",
                    )
                }
                if (row.manuallyAssigned != preview.manuallyAssigned) {
                    return@withTransaction OccurrenceReassignmentApplyOutcome.Stale(
                        "该位置的关联状态已变化，此预览已失效，未修改任何内容。",
                    )
                }
                if (row.legacySpanSlot != 0L ||
                    lexemeDao.spanHasLegacySlot(row.lyricLineId, row.utf16Start, row.utf16End)
                ) {
                    return@withTransaction OccurrenceReassignmentApplyOutcome.Stale(
                        "该歌词位置存在旧版重叠记录，未修改任何内容。",
                    )
                }
                val spanRows = lexemeDao.occurrencesAtSpan(
                    row.lyricLineId,
                    row.utf16Start,
                    row.utf16End,
                )
                if (spanRows.size != 1 || spanRows.single().occurrenceId != row.occurrenceId) {
                    return@withTransaction OccurrenceReassignmentApplyOutcome.Stale(
                        "该歌词位置存在多条记录，无法确定要更换的关联，未修改任何内容。",
                    )
                }
                val current = lexemeDao.lexemeById(row.lexemeId)
                    ?: return@withTransaction OccurrenceReassignmentApplyOutcome.Stale(
                        "当前关联词条已不存在，此预览已失效，未修改任何内容。",
                    )
                if (current.language != preview.language ||
                    current.normalizedForm != preview.normalizedForm ||
                    current.externalUuid != preview.current.externalUuid
                ) {
                    return@withTransaction OccurrenceReassignmentApplyOutcome.Stale(
                        "当前关联词条已变化，此预览已失效，未修改任何内容。",
                    )
                }
                val target = lexemeDao.lexemeById(targetLexemeId)
                    ?: return@withTransaction OccurrenceReassignmentApplyOutcome.Stale(
                        "所选词条已不存在，此预览已失效，未修改任何内容。",
                    )
                if (target.lexemeId == current.lexemeId) {
                    return@withTransaction OccurrenceReassignmentApplyOutcome.Stale(
                        "所选词条与当前关联相同，未修改任何内容。",
                    )
                }
                if (target.language != current.language ||
                    target.normalizedForm != current.normalizedForm
                ) {
                    return@withTransaction OccurrenceReassignmentApplyOutcome.Stale(
                        "所选词条与原词条不是同一语言与词头，无法更换。",
                    )
                }
                val updated = reassignmentDao.reassignOccurrence(
                    occurrenceId = preview.occurrenceId,
                    fromId = preview.current.lexemeId,
                    lineId = position.lyricLineId,
                    start = position.utf16Start,
                    end = position.utf16End,
                    surface = position.surface,
                    expectedManual = preview.manuallyAssigned,
                    toId = targetLexemeId,
                )
                if (updated != 1) {
                    return@withTransaction OccurrenceReassignmentApplyOutcome.Stale(
                        "该位置的关联已变化，此预览已失效，未修改任何内容。",
                    )
                }
                OccurrenceReassignmentApplyOutcome.Applied(
                    occurrenceId = preview.occurrenceId,
                    toLexemeId = targetLexemeId,
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            OccurrenceReassignmentApplyOutcome.Failed(
                "更换关联失败，未修改任何内容：${
                    error.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                }",
            )
        }
    }

    override suspend fun changeRecognitionDefault(
        language: String,
        normalizedForm: String,
        expectedCurrentExternalUuid: String,
        targetLexemeId: Long,
    ): RecognitionDefaultOutcome {
        return try {
            database.withTransaction {
                val group = lexemeDao.lexemesForHeadword(language, normalizedForm)
                when (
                    val validation = OccurrenceReassignmentPolicy.validateDefaultTransfer(
                        group = group,
                        expectedCurrentExternalUuid = expectedCurrentExternalUuid,
                        targetLexemeId = targetLexemeId,
                    )
                ) {
                    is OccurrenceReassignmentPolicy.DefaultTransferValidation.Invalid ->
                        return@withTransaction RecognitionDefaultOutcome.Stale(validation.reason)
                    OccurrenceReassignmentPolicy.DefaultTransferValidation.Valid -> Unit
                }
                val current = lexemeDao.findDesignatedLexeme(language, normalizedForm)
                    ?: return@withTransaction RecognitionDefaultOutcome.Stale(
                        "同名词条组缺少默认词条，请重新预览。",
                    )
                val cleared = reassignmentDao.clearRecognitionDefault(current.lexemeId)
                val set = reassignmentDao.setRecognitionDefault(targetLexemeId)
                check(cleared == 1 && set == 1) { "无法更新默认匹配词条" }
                lexemeDao.checkRecognitionDefaultInvariant()
                val designated = lexemeDao.findDesignatedLexeme(language, normalizedForm)
                check(designated?.lexemeId == targetLexemeId) { "默认匹配词条未生效" }
                RecognitionDefaultOutcome.Applied(
                    language = language,
                    normalizedForm = normalizedForm,
                    previousLexemeId = current.lexemeId,
                    newLexemeId = targetLexemeId,
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            RecognitionDefaultOutcome.Failed(
                "更改默认匹配词条失败，未修改任何内容：${
                    error.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                }",
            )
        }
    }
}
