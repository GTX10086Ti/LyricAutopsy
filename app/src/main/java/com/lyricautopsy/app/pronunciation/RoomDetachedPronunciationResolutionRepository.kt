package com.lyricautopsy.app.pronunciation

import androidx.room.withTransaction
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PronunciationPackDao
import com.lyricautopsy.app.data.PronunciationTargetEntity
import com.lyricautopsy.app.library.LexemeCreationOutcome
import com.lyricautopsy.app.library.LexemeCreationPolicy
import com.lyricautopsy.app.library.LexemeLibraryRepository
import com.lyricautopsy.app.library.NewLexemeDraft
import com.lyricautopsy.app.library.NewLexemePersonalAudio
import com.lyricautopsy.app.library.RoomLexemeLibraryRepository
import kotlinx.coroutines.CancellationException

/**
 * Ticket 25 · Spec line 178 · Story 46 · Check 37.
 *
 * Recovers dictionary-only annotations whose source head disappeared from
 * `vocabulary_entries`. The original target row (`dictionarySource`,
 * `language`, `normalizedForm`, `displayForm`, `flagged`, `readingNote`) is never
 * rewritten by dictionary removal or reimport; it reconnects passively when an
 * exact `(language, normalizedForm)` head exists again. Explicit resolution is
 * always transactional and revalidates preview expectations before moving data.
 */
class RoomDetachedPronunciationResolutionRepository(
    private val database: LyricAutopsyDatabase,
    private val lexemeLibraryRepository: LexemeLibraryRepository = RoomLexemeLibraryRepository(database),
    private val failureHook: () -> Unit = {},
) : DetachedPronunciationResolutionRepository {
    private val pronunciationDao: PronunciationPackDao get() = database.pronunciationPackDao()
    private val lexemeDao get() = database.lexemeDao()

    override suspend fun loadLinkOptions(sourceTargetId: Long): DetachedLinkOptions? =
        database.withTransaction {
            val sourceRow = pronunciationDao.targetById(sourceTargetId) ?: return@withTransaction null
            if (sourceRow.lexemeId != null) return@withTransaction null
            val sourceSnapshot = sourceRow.toSourceSnapshot(pronunciationDao.linksForTarget(sourceRow.id))
            val lexemes = lexemeDao.lexemesForHeadword(sourceRow.language, sourceRow.normalizedForm)
            val previews = lexemes.map { lexeme -> buildPreview(sourceSnapshot, lexeme) }
            DetachedLinkOptions(source = sourceSnapshot, candidates = previews)
        }

    private suspend fun buildPreview(
        sourceSnapshot: DetachedSourceSnapshot,
        lexeme: LexemeEntity,
    ): DetachedLinkCandidatePreview {
        val destTargetId = pronunciationDao.targetIdForLexeme(lexeme.lexemeId)
        val destTarget = destTargetId?.let { pronunciationDao.targetById(it) }
        val destLinks = destTargetId?.let { pronunciationDao.linksForTarget(it) }.orEmpty()
        val summary = ResolutionTargetSummary(
            lexemeId = lexeme.lexemeId,
            language = lexeme.language,
            normalizedForm = lexeme.normalizedForm,
            displayForm = lexeme.displayForm,
            reading = lexeme.reading?.takeIf { it.isNotBlank() }
                ?: lexeme.ipa?.takeIf { it.isNotBlank() },
            meaning = lexeme.baseMeaning?.takeIf { it.isNotBlank() },
            recognitionDefault = lexeme.recognitionDefault,
            targetId = destTargetId,
            flagged = destTarget?.flagged ?: false,
            readingNote = destTarget?.readingNote,
            links = destLinks,
        )
        return DetachedPronunciationResolutionPolicy.buildCandidatePreview(sourceSnapshot, summary)
    }

    override suspend fun clearDetachedFlag(sourceTargetId: Long): PreferenceMutationResult =
        runCatching {
            database.withTransaction {
                val row = pronunciationDao.targetById(sourceTargetId)
                    ?: return@withTransaction PreferenceMutationResult.Failed("存疑标注不存在")
                if (row.lexemeId != null) {
                    return@withTransaction PreferenceMutationResult.Failed("标注已关联词条")
                }
                pronunciationDao.updateFlagAndNote(row.id, false, row.readingNote)
                PreferenceMutationResult.Updated
            }
        }.getOrElse { PreferenceMutationResult.Failed(it.message ?: "取消存疑失败") }

    override suspend fun createLexemeFromDetached(
        sourceTargetId: Long,
        draft: NewLexemeDraft,
        expectedSource: DetachedSourceSnapshot,
        personalAudio: NewLexemePersonalAudio?,
    ): DetachedResolutionResult {
        val validation = LexemeCreationPolicy.validate(draft)
        if (!validation.isValid) {
            return DetachedResolutionResult.Failed("请检查词头与语言后再保存")
        }
        return try {
            database.withTransaction {
                val sourceRow = pronunciationDao.targetById(sourceTargetId)
                    ?: return@withTransaction DetachedResolutionResult.Stale(
                        DetachedPronunciationResolutionPolicy.STALE_MESSAGE,
                    )
                val sourceSnapshot = sourceRow.toSourceSnapshot(pronunciationDao.linksForTarget(sourceRow.id))
                if (sourceRow.lexemeId != null || !sourceSnapshot.matchesExpected(expectedSource)) {
                    return@withTransaction DetachedResolutionResult.Stale(
                        DetachedPronunciationResolutionPolicy.STALE_MESSAGE,
                    )
                }
                val outcome = lexemeLibraryRepository.create(draft, personalAudio)
                if (outcome !is LexemeCreationOutcome.Created) {
                    return@withTransaction DetachedResolutionResult.Failed(
                        (outcome as? LexemeCreationOutcome.Failed)?.reason ?: "新建词条未保存",
                    )
                }
                val destLexeme = lexemeDao.lexemeById(outcome.lexemeId)
                    ?: return@withTransaction DetachedResolutionResult.Failed("新建词条不存在")
                val resultingTargetId = moveOrMergeIntoLexeme(sourceRow, destLexeme)
                failureHook()
                DetachedResolutionResult.Success(lexemeId = outcome.lexemeId, targetId = resultingTargetId)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: RuntimeException) {
            DetachedResolutionResult.Failed(exception.message ?: "创建词条并迁移标注失败")
        }
    }

    override suspend fun linkDetachedToLexeme(
        sourceTargetId: Long,
        candidateLexemeId: Long,
        expected: DetachedResolutionExpectation,
    ): DetachedResolutionResult {
        if (expected.destinationLexemeId != candidateLexemeId || expected.sourceTargetId != sourceTargetId) {
            return DetachedResolutionResult.Failed("请明确选择一个目标词条")
        }
        return try {
            database.withTransaction {
                val sourceRow = pronunciationDao.targetById(sourceTargetId)
                    ?: return@withTransaction DetachedResolutionResult.Stale(
                        DetachedPronunciationResolutionPolicy.STALE_MESSAGE,
                    )
                val sourceFresh = DetachedPronunciationResolutionPolicy.isSourceFresh(
                    currentLexemeId = sourceRow.lexemeId,
                    currentDisplayForm = sourceRow.displayForm,
                    currentFlagged = sourceRow.flagged,
                    currentReadingNote = sourceRow.readingNote,
                    expected = expected,
                )
                if (!sourceFresh) {
                    return@withTransaction DetachedResolutionResult.Stale(
                        DetachedPronunciationResolutionPolicy.STALE_MESSAGE,
                    )
                }
                val destLexeme = lexemeDao.lexemeById(candidateLexemeId)
                if (destLexeme == null ||
                    destLexeme.language != sourceRow.language ||
                    destLexeme.normalizedForm != sourceRow.normalizedForm
                ) {
                    return@withTransaction DetachedResolutionResult.Stale(
                        DetachedPronunciationResolutionPolicy.STALE_MESSAGE,
                    )
                }
                val currentDestTargetId = pronunciationDao.targetIdForLexeme(candidateLexemeId)
                val currentDestTarget = currentDestTargetId?.let { pronunciationDao.targetById(it) }
                if (!DetachedPronunciationResolutionPolicy.isDestinationFresh(
                        destinationExists = destLexeme != null,
                        currentDestTargetId = currentDestTargetId,
                        currentDestFlagged = currentDestTarget?.flagged,
                        currentDestReadingNote = currentDestTarget?.readingNote,
                        expected = expected,
                    )
                ) {
                    return@withTransaction DetachedResolutionResult.Stale(
                        DetachedPronunciationResolutionPolicy.STALE_MESSAGE,
                    )
                }
                val resultingTargetId = moveOrMergeIntoLexeme(sourceRow, destLexeme)
                failureHook()
                DetachedResolutionResult.Success(lexemeId = candidateLexemeId, targetId = resultingTargetId)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: RuntimeException) {
            DetachedResolutionResult.Failed(exception.message ?: "关联标注失败")
        }
    }

    /**
     * Caller must already be inside a Room write transaction and hold fresh snapshots.
     * Never deletes files or recording rows, and never deletes the source target row
     * before every link has been re-homed or de-duplicated on the destination.
     */
    private suspend fun moveOrMergeIntoLexeme(
        source: PronunciationTargetEntity,
        destLexeme: LexemeEntity,
    ): Long {
        val destTargetId = pronunciationDao.targetIdForLexeme(destLexeme.lexemeId)
        if (destTargetId == null || destTargetId == source.id) {
            val updated = pronunciationDao.rehomeDictionaryTargetToLexeme(
                targetId = source.id,
                lexemeId = destLexeme.lexemeId,
                language = destLexeme.language,
                normalizedForm = destLexeme.normalizedForm,
                displayForm = destLexeme.displayForm,
                flagged = source.flagged,
                readingNote = source.readingNote,
            )
            check(updated == 1) { "迁移标注归属失败" }
            return source.id
        }

        val destTarget = pronunciationDao.targetById(destTargetId)
            ?: error("目标发音标注不存在")
        val destLinks = pronunciationDao.linksForTarget(destTargetId)
        val sourceLinks = pronunciationDao.linksForTarget(source.id)
        val preferredWinnerUuid = DetachedPronunciationResolutionPolicy.preferredWinner(
            sourceLinks = sourceLinks,
            destLinks = destLinks,
        )
        var nextSortOrder = (destLinks.maxOfOrNull { it.sortOrder } ?: 0) + 1
        for (sourceLink in sourceLinks.sortedWith(compareBy({ it.sortOrder }, { it.recordingUuid }))) {
            if (pronunciationDao.linkForTarget(destTargetId, sourceLink.recordingUuid) != null) {
                // Duplicate pair: destination row already intact; remove only the source pair row.
                pronunciationDao.deleteLink(source.id, sourceLink.recordingUuid)
            } else {
                val moved = pronunciationDao.reassignLinkToTarget(
                    oldTargetId = source.id,
                    newTargetId = destTargetId,
                    recordingUuid = sourceLink.recordingUuid,
                    sortOrder = nextSortOrder,
                )
                check(moved == 1) { "迁移发音关联失败" }
                nextSortOrder++
            }
        }
        check(pronunciationDao.countLinksForTarget(source.id) == 0) {
            "源发音目标仍有关联录音，已中止删除以避免级联清理"
        }
        pronunciationDao.deleteTargetById(source.id)
        pronunciationDao.updateFlagAndNote(
            destTargetId,
            DetachedPronunciationResolutionPolicy.mergeFlagged(destTarget.flagged, source.flagged),
            DetachedPronunciationResolutionPolicy.mergeNote(destTarget.readingNote, source.readingNote),
        )
        pronunciationDao.clearAllPreferred(destTargetId)
        for (link in pronunciationDao.linksForTarget(destTargetId)) {
            if (link.kind == "AUTO_STAR" && link.recordingUuid != preferredWinnerUuid) {
                pronunciationDao.deleteLink(destTargetId, link.recordingUuid)
            }
        }
        if (preferredWinnerUuid != null &&
            pronunciationDao.linkForTarget(destTargetId, preferredWinnerUuid) != null
        ) {
            pronunciationDao.setPreferredOnLink(destTargetId, preferredWinnerUuid)
        }
        check(pronunciationDao.countOrphanAutoStars(destTargetId) == 0) { "合并后出现未生效的自动星标" }
        return destTargetId
    }
}

private fun PronunciationTargetEntity.toSourceSnapshot(
    links: List<com.lyricautopsy.app.data.PronunciationLinkEntity>,
) = DetachedSourceSnapshot(
    targetId = id,
    language = language,
    normalizedForm = normalizedForm,
    displayForm = displayForm,
    dictionarySource = dictionarySource,
    flagged = flagged,
    readingNote = readingNote,
    links = links,
)

private fun DetachedSourceSnapshot.matchesExpected(expected: DetachedSourceSnapshot): Boolean =
    targetId == expected.targetId &&
        language == expected.language &&
        normalizedForm == expected.normalizedForm &&
        displayForm == expected.displayForm &&
        flagged == expected.flagged &&
        readingNote == expected.readingNote
