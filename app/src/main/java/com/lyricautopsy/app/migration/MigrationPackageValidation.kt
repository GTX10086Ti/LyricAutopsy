package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.UserOverrideField

/**
 * Cross-section validation of a complete backup content set.
 *
 * Each section codec already checks its own field shapes and row identities;
 * this object proves every parent chain between sections (Song → version →
 * line → Occurrence, Song/version → Grammar Pack and unbound markers, live clip
 * references → exact line/Occurrence). It is pure Kotlin and shared by export
 * assembly and preview/restore, so an unreadable or dangling backup is refused
 * before any write.
 */
object MigrationPackageValidation {
    data class Content(
        val tracks: List<ExportedTrack>,
        val lyricVersions: List<ExportedLyricVersion>,
        val lyricLines: List<ExportedLyricLine>,
        val lexemes: List<ExportedLexeme>,
        val occurrences: List<ExportedOccurrence>,
        val languagePacks: List<ExportedLanguagePack>,
        val reviewStates: List<ExportedReviewState>,
        val reviewEvents: List<ExportedReviewEvent>,
        val grammarPacks: List<ExportedGrammarPack>,
        val unboundGrammarMarkers: List<ExportedUnboundGrammarMarker>,
        val practiceClips: List<ExportedPracticeClip>,
        val userContent: List<ExportedUserContent>,
        val audioFiles: List<ExportedAudioFile>,
        val vocabularySettings: List<ExportedVocabularySettings> = emptyList(),
        val vocabularyGroups: List<ExportedVocabularyGroup> = emptyList(),
        val vocabularyMemberships: List<ExportedVocabularyMembership> = emptyList(),
        val vocabularyEntries: List<ExportedVocabularyEntry> = emptyList(),
        val studyPreferences: List<ExportedStudyPreference> = emptyList(),
        /** True for v3 packages: every supported language's settings must exist. */
        val vocabularyRequired: Boolean = false,
        /** Package schema version; legacy versions keep unique head forms. */
        val schemaVersion: Int = MIGRATION_PACKAGE_SCHEMA_VERSION,
    )

    fun rejection(content: Content): String? {
        MigrationTrackExport.rejectionReason(
            MigrationTrackExportSnapshot(
                tracks = content.tracks,
                lyricLines = content.lyricLines,
                lyricVersions = content.lyricVersions,
            ),
        )?.let { return it }
        MigrationLexemeExport.rejectionReason(
            MigrationLexemeExportSnapshot(
                lexemes = content.lexemes,
                occurrences = content.occurrences,
                languagePacks = content.languagePacks,
            ),
            content.schemaVersion,
        )?.let { return it }
        MigrationReviewExport.rejectionReason(
            MigrationReviewExportSnapshot(content.reviewStates, content.reviewEvents),
        )?.let { return it }
        MigrationGrammarExport.rejectionReason(
            MigrationGrammarExportSnapshot(content.grammarPacks, content.unboundGrammarMarkers),
        )?.let { return it }
        MigrationUserContentExport.rejectionReason(
            MigrationUserContentExportSnapshot(content.userContent),
        )?.let { return it }
        MigrationPracticeClipExport.rejectionReason(
            MigrationPracticeClipExportSnapshot(content.practiceClips),
        )?.let { return it }
        MigrationAudioExport.rejectionReason(content.audioFiles)?.let { return it }

        val trackUuids = content.tracks.map { it.externalUuid }.toSet()
        val versions = content.lyricVersions.map { it.trackUuid to it.versionUuid }.toSet()
        val lineKeys = content.lyricLines.map {
            Triple(it.trackUuid, it.versionUuid, it.lineKey)
        }.toSet()
        val lexemeUuids = content.lexemes.map { it.externalUuid }.toSet()
        val lexemeLanguages = content.lexemes.associate { it.externalUuid to it.language }
        val vocabulary = MigrationVocabularyExportSnapshot(
            settings = content.vocabularySettings,
            groups = content.vocabularyGroups,
            memberships = content.vocabularyMemberships,
            entries = content.vocabularyEntries,
            studyPreferences = content.studyPreferences,
        )
        MigrationVocabularyExport.rejectionReason(
            snapshot = vocabulary,
            lexemeUuids = lexemeUuids,
            vocabularyRequired = content.vocabularyRequired || !vocabulary.isEmpty(),
        )?.let { return it }
        val occurrenceIdentities = content.occurrences.map {
            listOf(it.trackUuid, it.versionUuid, it.lineKey, it.lexemeUuid, it.utf16Start)
        }.toSet()
        val packScopes = content.grammarPacks.map {
            it.metadata.trackExternalUuid to it.metadata.versionUuid
        }.toSet()

        for (occurrence in content.occurrences) {
            if (occurrence.trackUuid !in trackUuids) {
                return "出现位置引用了包内不存在的歌曲 ${occurrence.trackUuid}"
            }
            if ((occurrence.trackUuid to occurrence.versionUuid) !in versions) {
                return "出现位置引用了包内不存在的歌词版本 " +
                    "${occurrence.trackUuid}/${occurrence.versionUuid}"
            }
            if (Triple(occurrence.trackUuid, occurrence.versionUuid, occurrence.lineKey) !in lineKeys) {
                return "出现位置引用了包内不存在的歌词行 " +
                    "${occurrence.trackUuid}/${occurrence.versionUuid}/${occurrence.lineKey}"
            }
            if (occurrence.lexemeUuid !in lexemeUuids) {
                return "出现位置引用了包内不存在的词条 ${occurrence.lexemeUuid}"
            }
        }
        for (state in content.reviewStates) {
            if (state.lexemeUuid !in lexemeUuids) {
                return "复习状态引用了包内不存在的词条 ${state.lexemeUuid}"
            }
        }
        for (event in content.reviewEvents) {
            if (event.lexemeUuid !in lexemeUuids) {
                return "复习事件引用了包内不存在的词条 ${event.lexemeUuid}"
            }
        }
        for (entry in content.userContent) {
            if (entry.externalUuid !in lexemeUuids) {
                return "用户内容引用了包内不存在的词条 ${entry.externalUuid}"
            }
            val language = lexemeLanguages[entry.externalUuid]
            for (override in entry.overrides) {
                val field = UserOverrideField.fromStorageKey(override.field)
                    ?: return "用户内容 ${entry.externalUuid} 的覆盖层字段 " +
                        "\"${override.field}\" 无法识别"
                if (override.field != field.storageKey || !field.compatibleWith(language)) {
                    return "用户内容 ${entry.externalUuid} 的覆盖层字段 " +
                        "${override.field} 不适用于语言 $language"
                }
            }
        }
        for (pack in content.grammarPacks) {
            val track = pack.metadata.trackExternalUuid
            val version = pack.metadata.versionUuid
            if (track !in trackUuids) {
                return "语法提示引用了包内不存在的歌曲 $track"
            }
            if ((track to version) !in versions) {
                return "语法提示引用了包内不存在的歌词版本 $track/$version"
            }
        }
        for (marker in content.unboundGrammarMarkers) {
            val track = marker.trackExternalUuid
            val version = marker.versionUuid
            if (track !in trackUuids) {
                return "未绑定隐藏语法点标记引用了包内不存在的歌曲 $track"
            }
            if ((track to version) !in versions) {
                return "未绑定隐藏语法点标记引用了包内不存在的歌词版本 $track/$version"
            }
            if ((track to version) in packScopes) {
                return "隐藏语法点标记 $track/$version/${marker.lineKey}/${marker.pointKey} " +
                    "所属版本已有 Grammar Pack，不能重复列为未绑定标记"
            }
        }
        for (clip in content.practiceClips) {
            if (clip.trackUuid !in trackUuids) {
                return "练习片段 ${clip.externalUuid} 引用了包内不存在的歌曲 ${clip.trackUuid}"
            }
            if (clip.status == MigrationPracticeClipExport.STATUS_ATTACHED) {
                val version = clip.liveLineVersionUuid
                    ?: return "已附加的练习片段 ${clip.externalUuid} 缺少 liveLineVersionUuid"
                if ((clip.trackUuid to version) !in versions) {
                    return "已附加的练习片段 ${clip.externalUuid} 引用了包内不存在的歌词版本 " +
                        "${clip.trackUuid}/$version"
                }
                if (Triple(clip.trackUuid, version, clip.lineKey) !in lineKeys) {
                    return "已附加的练习片段 ${clip.externalUuid} 引用了包内不存在的歌词行 " +
                        "${clip.trackUuid}/$version/${clip.lineKey}"
                }
                val lexeme = clip.liveLexemeUuid
                if (lexeme != null) {
                    if (lexeme !in lexemeUuids) {
                        return "已附加的练习片段 ${clip.externalUuid} 的 live 出现位置引用了" +
                            "包内不存在的词条 $lexeme"
                    }
                    val start = clip.liveOccurrenceStart
                        ?: return "已附加的练习片段 ${clip.externalUuid} 的 live 出现位置缺少 " +
                            "liveOccurrenceStart"
                    val identity = listOf<Any>(
                        clip.trackUuid,
                        version,
                        clip.lineKey,
                        lexeme,
                        start,
                    )
                    if (identity !in occurrenceIdentities) {
                        return "已附加的练习片段 ${clip.externalUuid} 的 live 出现位置无法在" +
                            "包内解析：$lexeme@$start"
                    }
                }
            }
        }
        for (file in content.audioFiles) {
            // Pronunciation media entries are keyed by recordingUuid and are
            // validated against the pronunciationRecordings section instead.
            if (file.sourceKind == MigrationPronunciationMedia.SOURCE_KIND) continue
            if (file.trackUuid !in trackUuids) {
                return "音频记录引用了包内不存在的歌曲 ${file.trackUuid}"
            }
        }
        return null
    }
}
