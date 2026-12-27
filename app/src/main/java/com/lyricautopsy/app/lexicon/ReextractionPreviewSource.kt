package com.lyricautopsy.app.lexicon

import androidx.annotation.VisibleForTesting
import androidx.room.withTransaction
import com.lyricautopsy.app.data.LanguagePackEntity
import com.lyricautopsy.app.data.LanguagePackRepository
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.data.VocabularyImportedSenseRow
import com.lyricautopsy.app.library.SongDisplayName
import com.lyricautopsy.app.library.lyricVersionDisplayName
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.usercontent.ImportedLexemeFields
import com.lyricautopsy.app.usercontent.importedLexemeFields
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/** Outcome of asking for one Song's re-extraction preview. */
sealed interface ReextractionPreviewOutcome {
    data class Ready(val preview: ReextractionPreview) : ReextractionPreviewOutcome

    /** The Song, its active version or local storage cannot be read. */
    data class Unavailable(val message: String) : ReextractionPreviewOutcome

    /** The active Lyric version changed after the preview was requested. */
    data class Stale(val message: String) : ReextractionPreviewOutcome
}

/** Outcome of previewing one or more selected Songs together (Ticket 20). */
sealed interface ReextractionBatchPreviewOutcome {
    data class Ready(val batch: ReextractionBatchPreview) : ReextractionBatchPreviewOutcome

    data class Unavailable(val message: String) : ReextractionBatchPreviewOutcome
}

/** Outcome of confirming and applying a reviewed re-extraction preview. */
sealed interface ReextractionApplyOutcome {
    data class Applied(
        val songCount: Int,
        val changeCount: Int,
        val newLexemes: Int,
        val affectedClipsDetached: Int,
        val appliedSongs: List<ReextractionAppliedSong> = emptyList(),
    ) : ReextractionApplyOutcome

    /** A revalidated input changed; nothing was written and a fresh preview is required. */
    data class Stale(val message: String) : ReextractionApplyOutcome

    /** A write failed; the whole confirmed set was rolled back. */
    data class Failed(val message: String) : ReextractionApplyOutcome

    /** The source cannot apply changes in this environment. */
    data class Unavailable(val message: String) : ReextractionApplyOutcome
}

/**
 * Ticket 19/20 seam. [preview] snapshots exactly the Song's active Lyric
 * version, its stored occurrences, linked practice clips and current language
 * data, then compares without writing any table. [previewSongs] does the same
 * for several Songs in one snapshot. [apply] revalidates the entire reviewed
 * batch in one transaction before committing the accepted changes together.
 */
interface ReextractionPreviewSource {
    suspend fun preview(
        trackId: Long,
        expectedVersionUuid: String? = null,
    ): ReextractionPreviewOutcome

    /** Songs with an active Lyric version, for management multi-Song selection. */
    suspend fun availableSongs(): List<ReextractionSongTarget> = emptyList()

    /** Read-only comparison for several selected Songs in one consistent snapshot. */
    suspend fun previewSongs(trackIds: List<Long>): ReextractionBatchPreviewOutcome =
        ReextractionBatchPreviewOutcome.Unavailable("无法读取重新提取预览：本机数据不可用。")

    /**
     * Confirms a reviewed batch. Revalidates active versions, originals,
     * dictionary revisions, spans and affected clip links inside one Room
     * transaction; a stale input or any failure leaves the library unchanged.
     */
    suspend fun apply(batch: ReextractionBatchPreview): ReextractionApplyOutcome =
        ReextractionApplyOutcome.Unavailable("无法应用重新提取：本机数据不可用。")
}

/**
 * Room-backed preview/apply source over the same database. Preview and batch
 * preview never write; only an explicit [apply] writes, inside one transaction.
 */
@Singleton
class RoomReextractionPreviewSource @Inject constructor(
    private val database: LyricAutopsyDatabase,
    private val languagePackRepository: LanguagePackRepository,
    private val registry: LanguagePackRegistry,
) : ReextractionPreviewSource {
    private val lexemeDao get() = database.lexemeDao()

    /**
     * Test seam: invoked inside the apply transaction after each Song's writes.
     * Production leaves it as a no-op; tests throw to prove rollback.
     */
    @VisibleForTesting
    var failureHook: (Long) -> Unit = {}

    override suspend fun availableSongs(): List<ReextractionSongTarget> {
        return try {
            val tracks = database.trackDao().observeLibrary().first()
            database.withTransaction {
                tracks.mapNotNull { track ->
                    val active = track.activeVersionUuid?.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                    val version = database.lyricVersionDao().versionFor(track.trackId, active)
                    ReextractionSongTarget(
                        trackId = track.trackId,
                        songTitle = SongDisplayName.title(track.title),
                        activeVersionUuid = active,
                        activeVersionName = lyricVersionDisplayName(
                            version?.displayName,
                            version?.fileName,
                        ),
                        languageTag = version?.primaryLanguage ?: track.primaryLanguage,
                    )
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun preview(
        trackId: Long,
        expectedVersionUuid: String?,
    ): ReextractionPreviewOutcome {
        if (trackId <= 0L) return ReextractionPreviewOutcome.Unavailable("未找到这首歌。")
        return try {
            languagePackRepository.ensureSeeded()
            database.withTransaction {
                val descriptors = database.languagePackDao().packs()
                buildPreview(trackId, expectedVersionUuid, descriptors)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            ReextractionPreviewOutcome.Unavailable(
                "无法读取重新提取预览：${error.message ?: "本机数据不可用"}",
            )
        }
    }

    override suspend fun previewSongs(
        trackIds: List<Long>,
    ): ReextractionBatchPreviewOutcome {
        val ids = trackIds.distinct()
        if (ids.isEmpty()) {
            return ReextractionBatchPreviewOutcome.Ready(ReextractionBatchPreview(emptyList()))
        }
        return try {
            languagePackRepository.ensureSeeded()
            database.withTransaction {
                val descriptors = database.languagePackDao().packs()
                val previews = mutableListOf<ReextractionPreview>()
                for (trackId in ids) {
                    when (val outcome = buildPreview(trackId, null, descriptors)) {
                        is ReextractionPreviewOutcome.Ready -> previews += outcome.preview
                        is ReextractionPreviewOutcome.Stale ->
                            return@withTransaction ReextractionBatchPreviewOutcome.Unavailable(
                                outcome.message,
                            )
                        is ReextractionPreviewOutcome.Unavailable ->
                            return@withTransaction ReextractionBatchPreviewOutcome.Unavailable(
                                outcome.message,
                            )
                    }
                }
                ReextractionBatchPreviewOutcome.Ready(ReextractionBatchPreview(previews))
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            ReextractionBatchPreviewOutcome.Unavailable(
                "无法读取重新提取预览：${error.message ?: "本机数据不可用"}",
            )
        }
    }

    override suspend fun apply(batch: ReextractionBatchPreview): ReextractionApplyOutcome {
        if (batch.songs.isEmpty()) {
            return ReextractionApplyOutcome.Applied(
                songCount = 0,
                changeCount = 0,
                newLexemes = 0,
                affectedClipsDetached = 0,
            )
        }
        return try {
            languagePackRepository.ensureSeeded()
            database.withTransaction {
                val descriptors = database.languagePackDao().packs()
                // Phase 1: revalidate every selected Song before any write. A
                // stale input aborts the transaction with zero writes.
                val validated = mutableListOf<ReextractionPreview>()
                for (expected in batch.songs) {
                    val outcome = buildPreview(expected.trackId, expected.versionUuid, descriptors)
                    if (outcome !is ReextractionPreviewOutcome.Ready) {
                        val message = when (outcome) {
                            is ReextractionPreviewOutcome.Stale -> outcome.message
                            is ReextractionPreviewOutcome.Unavailable ->
                                "无法重新验证所选歌曲：${outcome.message}"
                            else -> "无法重新验证所选歌曲，请重新预览。"
                        }
                        throw ReextractionApplyAbort(message)
                    }
                    val fresh = outcome.preview
                    when (val validation = ReextractionApplyValidator.validate(expected, fresh)) {
                        is ReextractionValidation.Stale ->
                            throw ReextractionApplyAbort(validation.reason)
                        ReextractionValidation.Valid -> validated += fresh
                    }
                }

                // Phase 2: commit the accepted changes together. Any exception
                // escapes the transaction so every Song rolls back.
                val now = System.currentTimeMillis()
                var newLexemes = 0
                var detachedClips = 0
                val appliedSongs = mutableListOf<ReextractionAppliedSong>()
                for (fresh in validated) {
                    val result = applySong(fresh, now)
                    newLexemes += result.newLexemes
                    detachedClips += result.detachedClips
                    for (language in fresh.processedLanguages) {
                        lexemeDao.deletePendingExtraction(fresh.versionUuid, language)
                    }
                    failureHook(fresh.trackId)
                    appliedSongs += ReextractionAppliedSong(
                        trackId = fresh.trackId,
                        songTitle = fresh.songTitle,
                        versionUuid = fresh.versionUuid,
                        changes = fresh.pendingChangeCount,
                        affectedClips = fresh.affectedClips.size,
                    )
                }
                ReextractionApplyOutcome.Applied(
                    songCount = appliedSongs.size,
                    changeCount = appliedSongs.sumOf { it.changes },
                    newLexemes = newLexemes,
                    affectedClipsDetached = detachedClips,
                    appliedSongs = appliedSongs,
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (abort: ReextractionApplyAbort) {
            ReextractionApplyOutcome.Stale(abort.message ?: "输入已变化，请重新预览。")
        } catch (error: Exception) {
            ReextractionApplyOutcome.Failed(
                "应用重新提取失败，未修改任何内容：${
                    error.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                }",
            )
        }
    }

    private suspend fun buildPreview(
        trackId: Long,
        expectedVersionUuid: String?,
        descriptors: List<LanguagePackEntity>,
    ): ReextractionPreviewOutcome {
        if (trackId <= 0L) return ReextractionPreviewOutcome.Unavailable("未找到这首歌。")
        val activeVersion = database.trackLyricStateDao().activeVersionUuid(trackId)
        if (activeVersion.isNullOrBlank()) {
            return ReextractionPreviewOutcome.Unavailable(
                "这首歌还没有启用的歌词版本，无法预览。",
            )
        }
        if (!expectedVersionUuid.isNullOrBlank() && expectedVersionUuid != activeVersion) {
            return ReextractionPreviewOutcome.Stale(
                "当前歌词版本已切换，此预览已失效。请返回歌曲后重新打开。",
            )
        }
        val track = database.trackDao().trackFor(trackId)
            ?: return ReextractionPreviewOutcome.Unavailable("未找到这首歌。")
        val version = database.lyricVersionDao().versionFor(trackId, activeVersion)
        val lines = lexemeDao.lyricLinesForVersion(trackId, activeVersion)
        val occurrenceRows = lexemeDao
            .occurrenceSpanRowsForVersion(trackId, activeVersion)
            .groupBy { it.lyricLineId }
        val clips = database.practiceClipDao().clipsForTrack(trackId)

        val readyPacks = linkedMapOf<String, LanguagePack>()
        for (rawTag in lines.mapNotNull { it.language?.trim()?.takeIf(String::isNotEmpty) }.distinct()) {
            val language = SupportedLanguage.fromTag(rawTag) ?: continue
            val pack = registry.packFor(language) ?: continue
            val descriptor = descriptors.firstOrNull { it.language == language.tag }
            if (descriptor?.isInstalled == true) {
                readyPacks[language.tag] = pack
            }
        }
        val importedHeadwords = readyPacks.keys.associateWith { tag ->
            lexemeDao.importedHeadwordsFor(tag)
        }
        // Ticket 04: learner-created headwords are recognition candidates for
        // re-extraction too; dictionary-removal detection still reads only the
        // imported list above.
        val learnerCreatedHeadwords = readyPacks.keys.associateWith { tag ->
            lexemeDao.learnerCreatedHeadwordsFor(tag)
        }
        val removedDictionaryLanguages = readyPacks.keys.filter { tag ->
            val revision = lexemeDao.dictionaryRevisionFor(tag) ?: 0L
            revision > 0L && importedHeadwords[tag].isNullOrEmpty()
        }.toSet()
        val relevantLanguages = lines.mapNotNull { line ->
            SupportedLanguage.fromTag(line.language?.trim()?.takeIf(String::isNotEmpty))?.tag
        }.distinct().sorted()
        val dictionaryRevisions = relevantLanguages.associateWith { tag ->
            lexemeDao.dictionaryRevisionFor(tag) ?: 0L
        }
        val dictionaryDao = database.vocabularyDictionaryDao()

        val input = ReextractionPreviewInput(
            trackId = trackId,
            songTitle = SongDisplayName.title(track.title),
            versionUuid = activeVersion,
            versionName = lyricVersionDisplayName(version?.displayName, version?.fileName),
            lines = lines.map { line ->
                ReextractionLineSnapshot(
                    lyricLineId = line.lyricLineId,
                    lineKey = line.lineKey,
                    lineOrder = line.lineOrder,
                    startTimeMs = line.startTimeMs,
                    endTimeMs = line.endTimeMs,
                    language = line.language,
                    text = line.normalizedText,
                    occurrences = occurrenceRows[line.lyricLineId].orEmpty().map { row ->
                        ReextractionOccurrenceSnapshot(
                            occurrenceId = row.occurrenceId,
                            lexemeId = row.lexemeId,
                            language = row.language,
                            surface = row.surface,
                            utf16Start = row.utf16Start,
                            utf16End = row.utf16End,
                            normalizedForm = row.normalizedForm,
                            reading = row.reading,
                            ipa = row.ipa,
                            meaning = row.baseMeaning,
                            legacySpanSlot = row.legacySpanSlot,
                            manuallyAssigned = row.manuallyAssigned,
                        )
                    },
                )
            },
            readyPacks = readyPacks,
            importedHeadwords = importedHeadwords,
            learnerCreatedHeadwords = learnerCreatedHeadwords,
            removedDictionaryLanguages = removedDictionaryLanguages,
            clips = clips.map { clip ->
                ReextractionClipSnapshot(
                    clipId = clip.id,
                    externalUuid = clip.externalUuid,
                    name = clip.name,
                    occurrenceId = clip.occurrenceId,
                    lineKey = clip.lineKey,
                    contextText = clip.contextText,
                    selectedText = clip.selectedText,
                    startMs = clip.startMs,
                    endMs = clip.endMs,
                )
            },
            dictionaryRevisions = dictionaryRevisions,
        )
        val userContentDao = database.userContentDao()
        val preview = ReextractionPreviewPlanner.plan(input) { language, normalizedForm ->
            val learner = lexemeDao.findLexeme(language, normalizedForm)
                ?.takeIf { it.learnerCreated }
            if (learner != null) {
                // Ticket 04: a created entry resolves corrections over its saved
                // creation snapshot, including original blanks; imported senses
                // are never a fallback for it.
                val overrides = userContentDao.overridesFor(learner.lexemeId)
                    .associate { it.field to it.value }
                ImportedLexemeFields(
                    meaning = overrides[UserOverrideField.MEANING.storageKey] ?: learner.baseMeaning,
                    ipa = overrides[UserOverrideField.IPA.storageKey] ?: learner.ipa,
                    reading = overrides[UserOverrideField.READING.storageKey] ?: learner.reading,
                    partOfSpeech = learner.partOfSpeech,
                )
            } else {
                val senses = dictionaryDao.senses(language, normalizedForm)
                if (senses.isEmpty()) {
                    null
                } else {
                    importedLexemeFields(
                        senses.map { sense ->
                            VocabularyImportedSenseRow(
                                partOfSpeech = sense.partOfSpeech,
                                meaning = sense.meaning,
                                ipa = sense.ipa,
                                reading = sense.reading,
                            )
                        },
                    )
                }
            }
        }
        return ReextractionPreviewOutcome.Ready(preview)
    }

    private suspend fun applySong(
        preview: ReextractionPreview,
        now: Long,
    ): SongApplyResult {
        val obsolete = preview.changes.filter {
            it.kind == ReextractionChangeKind.REPLACEMENT ||
                it.kind == ReextractionChangeKind.REMOVAL
        }
        val proposed = preview.changes.filter {
            it.kind == ReextractionChangeKind.REPLACEMENT ||
                it.kind == ReextractionChangeKind.ADDITION
        }
        var detachedClips = 0
        for (change in obsolete) {
            val occurrenceId = change.before?.occurrenceId
                ?: error("缺少待移除的词条位置记录")
            // Detach only the obsolete live pointer first; line link, text,
            // offsets, absolute times, recording and name stay untouched.
            detachedClips += database.practiceClipDao().detachOccurrence(occurrenceId)
            val deleted = lexemeDao.deleteOccurrence(occurrenceId)
            check(deleted == 1) { "待替换的词条位置已不存在" }
        }
        var newLexemes = 0
        for (change in proposed) {
            val span = change.proposed ?: error("缺少待写入的词条位置")
            val languageTag = change.language
                ?: preview.lines.firstOrNull { it.lyricLineId == change.lineId }?.language
                ?: error("缺少词条语言")
            val pack = SupportedLanguage.fromTag(languageTag)?.let { registry.packFor(it) }
            val builtInMeaning = pack?.meaning(span.normalizedForm)
            val builtInReading = pack?.reading(span.normalizedForm)
            val existing = lexemeDao.findLexeme(languageTag, span.normalizedForm)
            val learnerCreated = existing?.learnerCreated == true
            val lexemeId = if (existing != null) {
                // Reuse the existing learning record untouched.
                existing.lexemeId
            } else {
                val insertedId = lexemeDao.insertLexeme(
                    LexemeEntity(
                        externalUuid = UUID.randomUUID().toString(),
                        language = languageTag,
                        normalizedForm = span.normalizedForm,
                        displayForm = if (builtInReading != null) {
                            span.normalizedForm
                        } else {
                            span.surface
                        },
                        partOfSpeech = pack?.partOfSpeech(span.normalizedForm),
                        ipa = pack?.ipa(span.normalizedForm),
                        reading = builtInReading,
                        baseMeaning = builtInMeaning,
                        meaningSource = if (builtInMeaning != null) {
                            LexemeProvenance.DICTIONARY.storageKey
                        } else {
                            null
                        },
                        createdAt = now,
                        learnerCreated = false,
                        recognitionDefault = 1,
                    ),
                )
                if (insertedId > 0L) {
                    newLexemes += 1
                    insertedId
                } else {
                    lexemeDao.findLexeme(languageTag, span.normalizedForm)?.lexemeId
                        ?: error("无法保存词条 ${span.normalizedForm}")
                }
            }
            val rowId = lexemeDao.insertOccurrences(
                listOf(
                    OccurrenceEntity(
                        lexemeId = lexemeId,
                        lyricLineId = change.lineId,
                        language = languageTag,
                        surface = span.surface,
                        utf16Start = span.utf16Start,
                        utf16End = span.utf16End,
                        // A learner-created entry has no dictionary gloss; keep the
                        // occurrence free of a copied meaning that could outrank
                        // the saved creation snapshot.
                        contextualMeaning = if (learnerCreated) null else builtInMeaning,
                        provenance = if (!learnerCreated && builtInMeaning != null) {
                            LexemeProvenance.DICTIONARY.storageKey
                        } else {
                            null
                        },
                        createdAt = now,
                    ),
                ),
            ).single()
            check(rowId != -1L) { "无法写入词条位置 ${span.surface}" }
        }
        return SongApplyResult(newLexemes = newLexemes, detachedClips = detachedClips)
    }

    private data class SongApplyResult(
        val newLexemes: Int,
        val detachedClips: Int,
    )

    /** Aborts the apply transaction so every previously written Song rolls back. */
    private class ReextractionApplyAbort(message: String) : Exception(message)
}
