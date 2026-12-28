package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.LEGACY_LYRIC_SPLIT_RULE

/**
 * Ticket 17 — pure merge rules for restoring a verified package into an
 * existing library.
 *
 * The preview reader only receives a flat [MigrationImportLibrarySnapshot]
 * (no database handle), and the write transaction re-runs the very same
 * comparisons against a fresh snapshot before touching any row. That keeps
 * "conflicting packages leave the library untouched" true both for the
 * preview the learner sees and for a stale preview confirmed after the local
 * library changed.
 *
 * Immutable lyric content is compared directly from its field values: a
 * missing `contentFingerprint` is normal (legacy versions have none), and even
 * an equal fingerprint never hides different stored source/lines (a
 * collision). Labels (`displayName`) are deliberately excluded: MERGE keeps
 * the local label, REPLACE adopts the imported one.
 */

/** One immutable lyric line, compared field by field without a digest. */
data class LocalImmutableLyricLine(
    val lineKey: String,
    val lineOrder: Int,
    val language: String?,
    val rawText: String,
    val rawStartTimeMs: Long,
    val rawEndTimeMs: Long?,
    val rawLineNumber: Int,
    val normalizedText: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val timingSource: String,
    val validityState: String,
    val inlineTimingMs: String?,
    val translationText: String?,
    val translationRow: Int?,
    val inlineRangesJson: String?,
)

/** Immutable content of one lyric version owned by [trackUuid]. */
data class LocalLyricVersionContent(
    val trackUuid: String,
    val fileName: String? = null,
    val primaryLanguage: String? = null,
    val isMixedLanguage: Boolean = false,
    val splitRule: String = "",
    val separator: String? = null,
    val contentFingerprint: String? = null,
    val createdAt: Long = 0L,
    val sourceText: String? = null,
    val lines: List<LocalImmutableLyricLine> = emptyList(),
) {
    /**
     * An upgraded Song may have its deterministic LEGACY placeholder row before
     * any lyric line was ever materialised (including zero-line old Songs). It
     * carries no content of its own, so importing material into it cannot
     * overwrite anything; every materialised version is compared strictly.
     */
    val isUnmaterializedLegacyPlaceholder: Boolean
        get() = splitRule == LEGACY_LYRIC_SPLIT_RULE &&
            contentFingerprint == null &&
            sourceText == null &&
            lines.isEmpty()
}

/** Local `(language, normalizedForm)` identity of one lexeme UUID. */
data class MigrationLexemeIdentity(
    val language: String,
    val normalizedForm: String,
)

/** Portable position of one occurrence: Song, version, line key and UTF-16 range. */
data class OccurrencePosition(
    val trackUuid: String,
    val versionUuid: String,
    val lineKey: String,
    val utf16Start: Int,
    val utf16End: Int,
) {
    fun label(): String =
        "$trackUuid/$versionUuid/$lineKey@$utf16Start–$utf16End"
}

/**
 * Library conflict detection shared by preview ([MigrationImportReader]) and
 * the write transaction ([com.lyricautopsy.app.data.MigrationImportDao]).
 */
object MigrationImportMerge {
    fun immutableLine(line: ExportedLyricLine): LocalImmutableLyricLine =
        LocalImmutableLyricLine(
            lineKey = line.lineKey,
            lineOrder = line.lineOrder,
            language = line.language,
            rawText = line.rawText,
            rawStartTimeMs = line.rawStartTimeMs,
            rawEndTimeMs = line.rawEndTimeMs,
            rawLineNumber = line.rawLineNumber,
            normalizedText = line.normalizedText,
            startTimeMs = line.startTimeMs,
            endTimeMs = line.endTimeMs,
            timingSource = line.timingSource,
            validityState = line.validityState,
            inlineTimingMs = line.inlineTimingMs,
            translationText = line.translationText,
            translationRow = line.translationRow,
            inlineRangesJson = line.inlineRangesJson,
        )

    private val lineOrder = compareBy<LocalImmutableLyricLine>({ it.lineOrder }, { it.lineKey })

    fun immutableLines(lines: List<ExportedLyricLine>): List<LocalImmutableLyricLine> =
        lines.map(::immutableLine).sortedWith(lineOrder)

    /** Builds the exact immutable content a package row describes. */
    fun localContentOf(
        version: ExportedLyricVersion,
        lines: List<ExportedLyricLine>,
    ): LocalLyricVersionContent = LocalLyricVersionContent(
        trackUuid = version.trackUuid,
        fileName = version.fileName,
        primaryLanguage = version.primaryLanguage,
        isMixedLanguage = version.isMixedLanguage,
        splitRule = version.splitRule,
        separator = version.separator,
        contentFingerprint = version.contentFingerprint,
        createdAt = version.createdAt,
        sourceText = version.sourceText,
        lines = immutableLines(
            lines.filter {
                it.trackUuid == version.trackUuid && it.versionUuid == version.versionUuid
            },
        ),
    )

    /**
     * All conflicts the package has against the local library. Blocking ones
     * prevent both MERGE and REPLACE; non-blocking ones are resolved by the
     * chosen mode (kept for local, added if missing).
     */
    fun conflicts(
        snapshot: MigrationImportSnapshot,
        local: MigrationImportLibrarySnapshot,
    ): List<MigrationImportConflict> {
        val conflicts = mutableListOf<MigrationImportConflict>()
        val assignments = occurrenceAssignments(snapshot, local)
        trackConflicts(snapshot, local, conflicts)
        lexemeConflicts(snapshot, local, conflicts)
        occurrenceConflicts(snapshot, local, assignments, conflicts)
        versionConflicts(snapshot, local, conflicts)
        reviewConflicts(snapshot, local, conflicts)
        grammarAndUserContentConflicts(snapshot, local, conflicts)
        clipConflicts(snapshot, local, assignments, conflicts)
        return conflicts
    }

    /** First blocking conflict description, or null when every mode may proceed. */
    fun blockingRejection(
        snapshot: MigrationImportSnapshot,
        local: MigrationImportLibrarySnapshot,
    ): String? {
        val blocking = conflicts(snapshot, local).filter { it.blocking }
        if (blocking.isEmpty()) return null
        return blocking.joinToString("；") { conflict -> conflict.detail }
    }

    private fun trackConflicts(
        snapshot: MigrationImportSnapshot,
        local: MigrationImportLibrarySnapshot,
        conflicts: MutableList<MigrationImportConflict>,
    ) {
        snapshot.tracks.forEach { track ->
            if (track.externalUuid in local.trackUuids) {
                conflicts += MigrationImportConflict(
                    kind = MigrationImportConflictKind.TRACK_UUID_EXISTS,
                    identity = track.externalUuid,
                    detail = "歌曲 ${track.title ?: track.externalUuid} 的 UUID ${track.externalUuid} 已在本机存在",
                )
            } else {
                local.trackFingerprints[track.sourceFingerprint]?.let { owner ->
                    conflicts += MigrationImportConflict(
                        kind = MigrationImportConflictKind.TRACK_FINGERPRINT_COLLISION,
                        identity = track.externalUuid,
                        detail = "歌曲 ${track.title ?: track.externalUuid} 的指纹与本机歌曲 $owner 相同但 UUID 不同，不能自动合并",
                        blocking = true,
                    )
                }
            }
        }
    }

    private fun lexemeConflicts(
        snapshot: MigrationImportSnapshot,
        local: MigrationImportLibrarySnapshot,
        conflicts: MutableList<MigrationImportConflict>,
    ) {
        snapshot.lexemes.forEach { lexeme ->
            val localIdentity = local.lexemeIdentities[lexeme.externalUuid]
            val localUuidExists = lexeme.externalUuid in local.lexemeUuids || localIdentity != null
            if (localUuidExists) {
                if (localIdentity != null && localIdentity != MigrationLexemeIdentity(
                        language = lexeme.language,
                        normalizedForm = lexeme.normalizedForm,
                    )
                ) {
                    conflicts += MigrationImportConflict(
                        kind = MigrationImportConflictKind.LEXEME_IDENTITY_CONFLICT,
                        identity = lexeme.externalUuid,
                        detail = "词条 ${lexeme.externalUuid} 在本机对应语言 " +
                            "${localIdentity.language} / 词形 ${localIdentity.normalizedForm}，" +
                            "与备份的 ${lexeme.language} / ${lexeme.normalizedForm} 不一致，不能合并",
                        blocking = true,
                    )
                } else {
                    conflicts += MigrationImportConflict(
                        kind = MigrationImportConflictKind.LEXEME_UUID_EXISTS,
                        identity = lexeme.externalUuid,
                        detail = "词条 ${lexeme.displayForm} 的 UUID ${lexeme.externalUuid} 已在本机存在",
                    )
                }
            }
            if (lexeme.recognitionDefault == 1) {
                val group = lexeme.language to lexeme.normalizedForm
                val localDefaultUuid = local.recognitionDefaults[group]
                if (localDefaultUuid != null && localDefaultUuid != lexeme.externalUuid) {
                    conflicts += MigrationImportConflict(
                        kind = MigrationImportConflictKind.RECOGNITION_DEFAULT_CONFLICT,
                        identity = lexeme.externalUuid,
                        detail = "词条 ${lexeme.displayForm}（${lexeme.language}/" +
                            "${lexeme.normalizedForm}）在备份中声明为识别默认，但本机该词头的" +
                            "默认为 $localDefaultUuid；合并时保留本机默认，备份词条作为同形词条保留",
                    )
                }
            }
        }
    }

    /**
     * Occurrence positions are compared by Song, version, line key and UTF-16
     * range, never by lexeme UUID. Local legacy same-range collisions stay
     * preserved and reported; an ordinary position with a different assignment
     * is offered as an explicit choice instead of being collapsed. Only a
     * genuine legacy collision may claim the legacy exception.
     */
    private fun occurrenceConflicts(
        snapshot: MigrationImportSnapshot,
        local: MigrationImportLibrarySnapshot,
        assignments: List<MigrationOccurrenceAssignment>,
        conflicts: MutableList<MigrationImportConflict>,
    ) {
        val assignmentByPosition = assignments.associateBy { it.position }
        snapshot.occurrences.forEach { occurrence ->
            val position = OccurrencePosition(
                trackUuid = occurrence.trackUuid,
                versionUuid = occurrence.versionUuid,
                lineKey = occurrence.lineKey,
                utf16Start = occurrence.utf16Start,
                utf16End = occurrence.utf16End,
            )
            val localLexemes = local.occurrencePositions[position]
            if (position in local.occurrenceCollisionPositions) {
                val includesBackupLexeme = localLexemes?.contains(occurrence.lexemeUuid) == true
                conflicts += MigrationImportConflict(
                    kind = MigrationImportConflictKind.OCCURRENCE_RANGE_COLLISION,
                    identity = position.label(),
                    detail = if (includesBackupLexeme) {
                        "本机同一歌词位置存在多条旧记录（旧版重复），保留全部本机记录，不合并新行：" +
                            position.label()
                    } else {
                        "本机同一歌词位置存在多条旧记录且不包含备份词条 " +
                            "${occurrence.lexemeUuid}，无法安全合并：" + position.label()
                    },
                    blocking = !includesBackupLexeme,
                )
            } else {
                val assignment = assignmentByPosition[position] ?: return@forEach
                conflicts += MigrationImportConflict(
                    kind = MigrationImportConflictKind.OCCURRENCE_ASSIGNMENT_CONFLICT,
                    identity = position.label(),
                    detail = assignment.describe(),
                )
            }
        }
    }

    /**
     * Every ordinary position (one local row, no legacy slot) whose assigned
     * lexeme differs from the backup. The local manual link is always the
     * default; the backup link is written only when the learner chooses it.
     */
    fun occurrenceAssignments(
        snapshot: MigrationImportSnapshot,
        local: MigrationImportLibrarySnapshot,
    ): List<MigrationOccurrenceAssignment> {
        val lexemeLabels = snapshot.lexemes.associate { lexeme ->
            lexeme.externalUuid to lexemeLabel(lexeme.displayForm, lexeme.reading)
        }
        return snapshot.occurrences
            .mapNotNull { occurrence ->
                val position = OccurrencePosition(
                    trackUuid = occurrence.trackUuid,
                    versionUuid = occurrence.versionUuid,
                    lineKey = occurrence.lineKey,
                    utf16Start = occurrence.utf16Start,
                    utf16End = occurrence.utf16End,
                )
                if (position in local.occurrenceCollisionPositions) return@mapNotNull null
                val localLexemes = local.occurrencePositions[position] ?: return@mapNotNull null
                if (localLexemes.size != 1 || occurrence.lexemeUuid in localLexemes) {
                    return@mapNotNull null
                }
                val localUuid = localLexemes.single()
                MigrationOccurrenceAssignment(
                    position = position,
                    localLexemeUuid = localUuid,
                    localLexemeLabel = local.lexemeIdentities[localUuid]?.let { identity ->
                        lexemeLabel(identity.normalizedForm, local.lexemeReadings[localUuid])
                    } ?: localUuid,
                    localManuallyAssigned = local.occurrenceManualAssignments[position] == true,
                    backupLexemeUuid = occurrence.lexemeUuid,
                    backupLexemeLabel = lexemeLabels[occurrence.lexemeUuid]
                        ?: occurrence.surface,
                    backupManuallyAssigned = occurrence.manuallyAssigned,
                    clipCount = snapshot.practiceClips.count { clip ->
                        clip.liveOccurrenceStart == position.utf16Start &&
                            clip.liveLineVersionUuid == position.versionUuid &&
                            clip.lineKey == position.lineKey
                    },
                )
            }
            .sortedWith(
                compareBy(
                    { it.position.trackUuid },
                    { it.position.versionUuid },
                    { it.position.lineKey },
                    { it.position.utf16Start },
                    { it.position.utf16End },
                ),
            )
    }

    private fun versionConflicts(
        snapshot: MigrationImportSnapshot,
        local: MigrationImportLibrarySnapshot,
        conflicts: MutableList<MigrationImportConflict>,
    ) {
        val linesByVersion = snapshot.lyricLines.groupBy { it.versionUuid }
        snapshot.lyricVersions.forEach { version ->
            val existing = local.lyricVersions[version.versionUuid] ?: return@forEach
            val blocking = versionBlockingConflict(
                version = version,
                packageLines = linesByVersion[version.versionUuid].orEmpty(),
                local = existing,
            )
            if (blocking != null) {
                conflicts += blocking
            } else {
                conflicts += MigrationImportConflict(
                    kind = MigrationImportConflictKind.LYRIC_VERSION_EXISTS,
                    identity = version.versionUuid,
                    detail = "歌曲 ${version.trackUuid} 的歌词版本 ${version.versionUuid} 已在本机存在",
                )
            }
        }
    }

    private fun versionBlockingConflict(
        version: ExportedLyricVersion,
        packageLines: List<ExportedLyricLine>,
        local: LocalLyricVersionContent,
    ): MigrationImportConflict? {
        if (local.trackUuid != version.trackUuid) {
            return MigrationImportConflict(
                kind = MigrationImportConflictKind.LYRIC_VERSION_FOREIGN_OWNER,
                identity = version.versionUuid,
                detail = "歌词版本 ${version.versionUuid} 在本机属于歌曲 ${local.trackUuid}，" +
                    "不能导入到歌曲 ${version.trackUuid}",
                blocking = true,
            )
        }
        val packageContent = localContentOf(version, packageLines)
        val directEqual = normalized(local) == normalized(packageContent)
        if (directEqual) return null
        if (local.isUnmaterializedLegacyPlaceholder) return null
        val bothFingerprints = local.contentFingerprint != null && version.contentFingerprint != null
        if (bothFingerprints && local.contentFingerprint == version.contentFingerprint) {
            return MigrationImportConflict(
                kind = MigrationImportConflictKind.LYRIC_VERSION_FINGERPRINT_COLLISION,
                identity = version.versionUuid,
                detail = "歌词版本 ${version.versionUuid} 的 contentFingerprint 与本机相同，" +
                    "但保存的原文或歌词行不同，不能视为同一版本",
                blocking = true,
            )
        }
        val fingerprintNote = if (bothFingerprints) "（contentFingerprint 不一致）" else ""
        return MigrationImportConflict(
            kind = MigrationImportConflictKind.LYRIC_VERSION_CONTENT_CONFLICT,
            identity = version.versionUuid,
            detail = "歌词版本 ${version.versionUuid} 与本机同标识版本的原文或歌词行不一致$fingerprintNote，" +
                "不能覆盖本机已有版本",
            blocking = true,
        )
    }

    private fun normalized(content: LocalLyricVersionContent): LocalLyricVersionContent =
        content.copy(lines = content.lines.sortedWith(lineOrder))

    private fun reviewConflicts(
        snapshot: MigrationImportSnapshot,
        local: MigrationImportLibrarySnapshot,
        conflicts: MutableList<MigrationImportConflict>,
    ) {
        snapshot.reviewStates.forEach { state ->
            if (state.lexemeUuid in local.reviewStateLexemeUuids) {
                conflicts += MigrationImportConflict(
                    kind = MigrationImportConflictKind.REVIEW_STATE_EXISTS,
                    identity = state.lexemeUuid,
                    detail = "词条 ${state.lexemeUuid} 的复习状态已在本机存在",
                )
            }
        }
        snapshot.reviewEvents.forEach { event ->
            if (event.externalUuid in local.reviewEventUuids) {
                conflicts += MigrationImportConflict(
                    kind = MigrationImportConflictKind.REVIEW_EVENT_EXISTS,
                    identity = event.externalUuid,
                    detail = "复习事件 ${event.externalUuid} 已在本机记录",
                )
            }
        }
    }

    private fun grammarAndUserContentConflicts(
        snapshot: MigrationImportSnapshot,
        local: MigrationImportLibrarySnapshot,
        conflicts: MutableList<MigrationImportConflict>,
    ) {
        snapshot.grammarPacks.forEach { pack ->
            val uuid = pack.metadata.trackExternalUuid
            val versionUuid = pack.metadata.versionUuid
            if (uuid in local.grammarPackTrackUuids ||
                "$uuid|$versionUuid" in local.grammarPackScopes
            ) {
                conflicts += MigrationImportConflict(
                    kind = MigrationImportConflictKind.GRAMMAR_PACK_EXISTS,
                    identity = if (versionUuid.isBlank()) uuid else "$uuid/$versionUuid",
                    detail = "歌曲 $uuid 的歌词版本 $versionUuid 的 Grammar Pack 已在本机存在",
                )
            }
        }
        snapshot.userContent.forEach { entry ->
            if (entry.externalUuid in local.userContentLexemeUuids) {
                conflicts += MigrationImportConflict(
                    kind = MigrationImportConflictKind.USER_CONTENT_EXISTS,
                    identity = entry.externalUuid,
                    detail = "词条 ${entry.externalUuid} 的笔记或覆盖层已在本机存在",
                )
            }
        }
    }

    /**
     * A clip's live link is resolved through the surviving occurrence at its
     * portable position before its contents are compared, so a conflicting
     * assignment never looks like a changed clip. One link is kept either way;
     * a genuinely edited range or snapshot stays a blocking content conflict.
     */
    private fun clipConflicts(
        snapshot: MigrationImportSnapshot,
        local: MigrationImportLibrarySnapshot,
        assignments: List<MigrationOccurrenceAssignment>,
        conflicts: MutableList<MigrationImportConflict>,
    ) {
        val reconciled = assignments.mapTo(HashSet()) { assignment ->
            Triple(
                assignment.position.versionUuid,
                assignment.position.lineKey,
                assignment.position.utf16Start,
            )
        }
        snapshot.practiceClips.forEach { clip ->
            val atConflictingPosition = clip.liveOccurrenceStart != null &&
                Triple(clip.liveLineVersionUuid, clip.lineKey, clip.liveOccurrenceStart) in reconciled
            val existingContent = local.practiceClipContents[clip.externalUuid]
            if (existingContent != null) {
                if (existingContent.withoutLiveLink() != clip.withoutLiveLink()) {
                    conflicts += MigrationImportConflict(
                        kind = MigrationImportConflictKind.PRACTICE_CLIP_CONTENT_CONFLICT,
                        identity = clip.externalUuid,
                        detail = "练习片段 ${clip.externalUuid} 在本机已存在但内容不同" +
                            "（区间、文本或 live 引用不一致），不能覆盖本机片段",
                        blocking = true,
                    )
                } else if (!atConflictingPosition && existingContent != clip) {
                    conflicts += MigrationImportConflict(
                        kind = MigrationImportConflictKind.PRACTICE_CLIP_LIVE_LINK_CHANGED,
                        identity = clip.externalUuid,
                        detail = "练习片段 ${clip.externalUuid} 的快照相同但本机 live 关联词条不同，" +
                            "保留本机关联",
                    )
                } else {
                    conflicts += MigrationImportConflict(
                        kind = MigrationImportConflictKind.PRACTICE_CLIP_EXISTS,
                        identity = clip.externalUuid,
                        detail = "练习片段 ${clip.externalUuid} 已在本机存在",
                    )
                }
            } else if (clip.externalUuid in local.practiceClipUuids) {
                conflicts += MigrationImportConflict(
                    kind = MigrationImportConflictKind.PRACTICE_CLIP_EXISTS,
                    identity = clip.externalUuid,
                    detail = "练习片段 ${clip.externalUuid} 已在本机存在",
                )
            }
        }
    }

    /** Clip snapshot without the live occurrence link, reconciled separately. */
    private fun ExportedPracticeClip.withoutLiveLink(): ExportedPracticeClip =
        copy(liveLineVersionUuid = null, liveLexemeUuid = null, liveOccurrenceStart = null)

    /** `生 · せい` when a reading is known, otherwise just the form. */
    private fun lexemeLabel(form: String, reading: String?): String =
        if (reading.isNullOrBlank()) form else "$form · $reading"
}
