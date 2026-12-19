package com.lyricautopsy.app.lexicon

import androidx.room.withTransaction
import com.lyricautopsy.app.data.LanguagePackRepository
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.VocabularyImportedSenseRow
import com.lyricautopsy.app.library.SongDisplayName
import com.lyricautopsy.app.library.lyricVersionDisplayName
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.usercontent.importedLexemeFields
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** Outcome of asking for one Song's read-only re-extraction preview. */
sealed interface ReextractionPreviewOutcome {
    data class Ready(val preview: ReextractionPreview) : ReextractionPreviewOutcome

    /** The Song, its active version or local storage cannot be read. */
    data class Unavailable(val message: String) : ReextractionPreviewOutcome

    /** The active Lyric version changed after the preview was requested. */
    data class Stale(val message: String) : ReextractionPreviewOutcome
}

/**
 * Ticket 19 read-only seam. Implementations snapshot exactly the Song's active
 * Lyric version, its stored occurrences, linked practice clips and current
 * language data, then compare without writing any table.
 */
interface ReextractionPreviewSource {
    suspend fun preview(
        trackId: Long,
        expectedVersionUuid: String? = null,
    ): ReextractionPreviewOutcome
}

/**
 * Room-backed read-only preview over the same database. It never calls the
 * extraction service or any write DAO: the comparison is produced purely from
 * a consistent snapshot and can be cancelled or abandoned safely.
 */
@Singleton
class RoomReextractionPreviewSource @Inject constructor(
    private val database: LyricAutopsyDatabase,
    private val languagePackRepository: LanguagePackRepository,
    private val registry: LanguagePackRegistry,
) : ReextractionPreviewSource {
    override suspend fun preview(
        trackId: Long,
        expectedVersionUuid: String?,
    ): ReextractionPreviewOutcome {
        if (trackId <= 0L) return ReextractionPreviewOutcome.Unavailable("未找到这首歌。")
        return try {
            languagePackRepository.ensureSeeded()
            val descriptors = languagePackRepository.packs.first()
            database.withTransaction {
                val activeVersion = database.trackLyricStateDao().activeVersionUuid(trackId)
                if (activeVersion.isNullOrBlank()) {
                    return@withTransaction ReextractionPreviewOutcome.Unavailable(
                        "这首歌还没有启用的歌词版本，无法预览。",
                    )
                }
                if (!expectedVersionUuid.isNullOrBlank() && expectedVersionUuid != activeVersion) {
                    return@withTransaction ReextractionPreviewOutcome.Stale(
                        "当前歌词版本已切换，此预览已失效。请返回歌曲后重新打开。",
                    )
                }
                val track = database.trackDao().trackFor(trackId)
                    ?: return@withTransaction ReextractionPreviewOutcome.Unavailable("未找到这首歌。")
                val version = database.lyricVersionDao().versionFor(trackId, activeVersion)
                val lines = database.lexemeDao().lyricLinesForVersion(trackId, activeVersion)
                val occurrenceRows = database.lexemeDao()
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
                    database.lexemeDao().importedHeadwordsFor(tag)
                }
                val removedDictionaryLanguages = readyPacks.keys.filter { tag ->
                    val revision = database.lexemeDao().dictionaryRevisionFor(tag) ?: 0L
                    revision > 0L && importedHeadwords[tag].isNullOrEmpty()
                }.toSet()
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
                                )
                            },
                        )
                    },
                    readyPacks = readyPacks,
                    importedHeadwords = importedHeadwords,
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
                )
                val preview = ReextractionPreviewPlanner.plan(input) { language, normalizedForm ->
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
                ReextractionPreviewOutcome.Ready(preview)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            ReextractionPreviewOutcome.Unavailable(
                "无法读取重新提取预览：${error.message ?: "本机数据不可用"}",
            )
        }
    }
}
