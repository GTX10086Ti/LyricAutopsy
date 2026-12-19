package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.MigrationVocabularyExportDao
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.study.ScopeMode
import com.lyricautopsy.app.study.StudyPreference
import javax.inject.Inject

/**
 * Read-only seam for the v3 vocabulary sections.
 *
 * [includeDictionaries] is the learner's export choice: true includes every
 * imported dictionary head and all its ordered senses (even when a language's
 * dictionary is empty); false marks every language's dictionary omitted and
 * writes no entry rows. Personal vocabulary data (scope, groups, memberships,
 * study preferences and corrections in `userContent`) is always exported.
 */
interface MigrationVocabularyExportSource {
    suspend fun snapshot(includeDictionaries: Boolean): MigrationVocabularyExportSnapshot
}

/**
 * Default for hand-built unit-test assemblers: both supported languages with
 * the neutral ALL scope and an empty dictionary (included or omitted as asked).
 */
object EmptyMigrationVocabularyExportSource : MigrationVocabularyExportSource {
    override suspend fun snapshot(includeDictionaries: Boolean): MigrationVocabularyExportSnapshot =
        MigrationVocabularyExportSnapshot(
            settings = SupportedLanguage.entries
                .sortedBy { it.tag }
                .map { language ->
                    ExportedVocabularySettings(
                        language = language.tag,
                        scopeMode = ScopeMode.ALL.storageKey,
                        dictionaryIncluded = includeDictionaries,
                    )
                },
        )
}

/** A vocabulary layer that cannot be exported honestly without losing data. */
class MigrationVocabularyExportRejection(reason: String) : Exception(reason)

/**
 * Aggregates one transactional Room snapshot into the v3 vocabulary sections.
 *
 * Rows are written in canonical portable order (settings by language, groups by
 * `(language, groupKey)`, memberships by the triple, entries by K with senses
 * in display order, preferences by UUID). Every learning record contributes its
 * effective preference, including FOLLOW, so a replacement restore can reset a
 * prior exception.
 *
 * Incomplete initial recognition passes are reported instead of exported: a
 * version that still owes first-pass work could otherwise look complete while
 * missing occurrences.
 */
class RoomMigrationVocabularyExportSource @Inject constructor(
    private val dao: MigrationVocabularyExportDao,
) : MigrationVocabularyExportSource {
    override suspend fun snapshot(includeDictionaries: Boolean): MigrationVocabularyExportSnapshot {
        val raw = dao.snapshot()

        if (raw.pendingExtractions.isNotEmpty()) {
            val detail = raw.pendingExtractions
                .take(3)
                .joinToString("、") { "${it.versionUuid}（${it.language}）" }
            val more = if (raw.pendingExtractions.size > 3) " 等" else ""
            throw MigrationVocabularyExportRejection(
                "有 ${raw.pendingExtractions.size} 项首次词条识别尚未完成：$detail$more；" +
                    "请先打开相关歌曲并完成对应歌词版本的首次词条识别后再导出备份，" +
                    "以免备份缺少尚未识别的词条",
            )
        }

        val supportedTags = SupportedLanguage.entries.map { it.tag }.toSet()
        val statesByLanguage = LinkedHashMap<String, String>()
        for (state in raw.languageStates) {
            if (state.language !in supportedTags) {
                throw MigrationVocabularyExportRejection(
                    "学习范围状态包含不支持的语言：${state.language}，无法确定如何导出",
                )
            }
            if (statesByLanguage.put(state.language, state.scopeMode) != null) {
                throw MigrationVocabularyExportRejection(
                    "语言 ${state.language} 的学习范围状态重复，无法确定以哪一份为准",
                )
            }
            if (state.scopeMode != ScopeMode.ALL.storageKey &&
                state.scopeMode != ScopeMode.SELECTED.storageKey
            ) {
                throw MigrationVocabularyExportRejection(
                    "语言 ${state.language} 的学习范围模式无效：${state.scopeMode}",
                )
            }
        }

        val settings = SupportedLanguage.entries
            .sortedBy { it.tag }
            .map { language ->
                ExportedVocabularySettings(
                    language = language.tag,
                    scopeMode = statesByLanguage[language.tag] ?: ScopeMode.ALL.storageKey,
                    dictionaryIncluded = includeDictionaries,
                )
            }

        val groups = raw.groups
            .sortedWith(compareBy({ it.language }, { it.groupKey }))
            .map { group ->
                ExportedVocabularyGroup(
                    language = group.language,
                    groupKey = group.groupKey,
                    displayName = group.displayName,
                    selected = group.selected,
                )
            }

        val memberships = raw.memberships
            .sortedWith(compareBy({ it.language }, { it.groupKey }, { it.normalizedForm }))
            .map { membership ->
                ExportedVocabularyMembership(
                    language = membership.language,
                    groupKey = membership.groupKey,
                    normalizedForm = membership.normalizedForm,
                )
            }

        val sensesByHead = raw.senses.groupBy { it.language to it.normalizedForm }
        val entries = if (!includeDictionaries) {
            emptyList()
        } else {
            raw.entries
                .sortedWith(compareBy({ it.language }, { it.normalizedForm }))
                .map { entry ->
                    val senses = sensesByHead[entry.language to entry.normalizedForm]
                        .orEmpty()
                        .sortedBy { it.senseOrder }
                        .map { sense ->
                            ExportedVocabularySense(
                                partOfSpeech = sense.partOfSpeech,
                                meaning = sense.meaning,
                                ipa = sense.ipa,
                                reading = sense.reading,
                            )
                        }
                    ExportedVocabularyEntry(
                        language = entry.language,
                        normalizedForm = entry.normalizedForm,
                        displayForm = entry.displayForm,
                        senses = senses,
                    )
                }
        }

        val studyPreferences = raw.learningRecords
            .sortedBy { it.externalUuid }
            .map { record ->
                val preference = record.preference
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: StudyPreference.FOLLOW.storageKey
                if (StudyPreference.entries.none { it.storageKey == preference }) {
                    throw MigrationVocabularyExportRejection(
                        "词条 ${record.externalUuid} 的学习偏好无效：$preference，" +
                            "为避免导出无法还原的偏好，本次导出被拒绝",
                    )
                }
                ExportedStudyPreference(
                    lexemeUuid = record.externalUuid,
                    preference = preference,
                )
            }

        val snapshot = MigrationVocabularyExportSnapshot(
            settings = settings,
            groups = groups,
            memberships = memberships,
            entries = entries,
            studyPreferences = studyPreferences,
        )
        MigrationVocabularyExport.rejectionReason(
            snapshot = snapshot,
            lexemeUuids = raw.learningRecords.map { it.externalUuid }.toSet(),
        )?.let { throw MigrationVocabularyExportRejection(it) }
        return snapshot
    }
}
