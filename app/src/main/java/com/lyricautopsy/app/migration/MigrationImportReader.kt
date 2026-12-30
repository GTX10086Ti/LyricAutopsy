package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.LEGACY_LYRIC_SPLIT_RULE
import com.lyricautopsy.app.data.LEGACY_LYRIC_VERSION_DISPLAY_NAME
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonValue

/**
 * Builds T17's import preview from a package that has **already** passed
 * [MigrationPackageVerifier]. This object never sees a database handle: local
 * identity is supplied as a plain [MigrationImportLibrarySnapshot], so "the
 * preview did not write anything" is a property of the type, not a promise.
 *
 * Every section is read with the same codecs the exporter wrote, with
 * schema-specific validation for v1 (original section list, original field
 * shapes normalized to the deterministic LEGACY version) and v2 (versioned
 * lyrics, occurrence identities, grammar packs/unbound markers, practice
 * clips). The one deliberate exception is a package with duplicate stable ids
 * inside itself: T16's section codecs throw on those, but T17 must *show* them
 * as a blocking conflict instead of hiding them behind a generic parse error.
 */
object MigrationImportReader {
    /** Reads a verified package; a rejection names the section that cannot be trusted. */
    fun read(
        verified: MigrationPackageVerification.Verified,
        local: MigrationImportLibrarySnapshot,
    ): MigrationImportRead {
        val packageValue = verified.packageValue
        packageRejection(packageValue)?.let { return MigrationImportRead.Rejected(it) }
        val sections = packageValue.sections
        val duplicateConflicts = duplicatesInPackage(
            sections,
            packageValue.manifest.schemaVersion,
        )

        val decoded = runCatching { decodeSnapshot(packageValue) }
        if (decoded.isFailure) {
            if (duplicateConflicts.isNotEmpty()) {
                // The duplicate rows are already visible as a blocking conflict;
                // cancel is the only legal action, so no typed rows are needed.
                return MigrationImportRead.Ready(
                    preview = previewOf(
                        verified,
                        duplicateConflicts,
                        audio = emptyList(),
                    ),
                    snapshot = emptySnapshot(packageValue),
                )
            }
            return MigrationImportRead.Rejected(
                decoded.exceptionOrNull()?.message ?: "迁移包数据段无法读取，已取消导入",
            )
        }

        val snapshot = decoded.getOrThrow()
        val structural = structuralRejection(snapshot)
        if (structural != null) return MigrationImportRead.Rejected(structural)
        // Ticket 24: broken owner references (neither package lexemes nor local
        // lexemes) are rejected before preview can become a write.
        MigrationPronunciationTargets.rejectionReason(
            snapshot.pronunciationTargets,
            allowedLexemeUuids = snapshot.lexemes.mapTo(HashSet()) { it.externalUuid } + local.lexemeUuids,
        )?.let { return MigrationImportRead.Rejected(it) }
        // Ticket 26: pending requests carry optional source/suggested-lexeme
        // references. A deleted source song or missing suggested lexeme is valid
        // (target suggestion resolves to NULL); only structure/identity fails.
        MigrationPendingPronunciations.rejectionReason(snapshot.pendingPronunciations)
            ?.let { return MigrationImportRead.Rejected(it) }
        // Ticket 28: validate portable pronunciation identities and their references
        // before preview, so a broken graph can never become a write.
        MigrationPronunciationPacks.rejectionReason(snapshot.pronunciationPacks)
            ?.let { return MigrationImportRead.Rejected(it) }
        MigrationPronunciationRecordings.rejectionReason(
            snapshot.pronunciationRecordings,
            allowedPackUuids = snapshot.pronunciationPacks.map { it.packUuid }.toSet(),
        )?.let { return MigrationImportRead.Rejected(it) }
        MigrationPronunciationLinks.rejectionReason(
            snapshot.pronunciationLinks,
            allowedRecordingUuids = snapshot.pronunciationRecordings
                .map { it.recordingUuid }.toSet(),
            allowedLexemeUuids = snapshot.lexemes.map { it.externalUuid }.toSet() +
                local.lexemeUuids,
        )?.let { return MigrationImportRead.Rejected(it) }
        pronunciationMediaRejection(snapshot, verified)
            ?.let { return MigrationImportRead.Rejected(it) }

        val audio = audioPreview(snapshot, verified, packageValue.manifest.mediaPolicy)
        val conflicts = duplicateConflicts +
            MigrationImportMerge.conflicts(snapshot, local)
        return MigrationImportRead.Ready(
            preview = previewOf(
                verified = verified,
                conflicts = conflicts,
                audio = audio,
                occurrenceAssignments = MigrationImportMerge.occurrenceAssignments(snapshot, local),
                pronunciationMedia = pronunciationMediaPreview(snapshot, verified),
            ),
            snapshot = snapshot,
            expectedActiveVersions = snapshot.tracks.associate { track ->
                track.externalUuid to local.activeVersionUuids[track.externalUuid]
            },
            expectedVocabulary = local.vocabulary,
        )
    }

    /**
     * A package is only normalized after its format marker, schema version,
     * schema-specific section list, manifest counts and section checksums all
     * agree. Rechecking here (in addition to the verifier gate) keeps the
     * reader safe even when a caller hands it a hand-built Verified value.
     */
    private fun packageRejection(packageValue: MigrationPackage): String? {
        val manifest = packageValue.manifest
        val sections = packageValue.sections
        if (manifest.format != MIGRATION_PACKAGE_FORMAT) {
            return "不是 LyricAutopsy 迁移包：format 为 ${manifest.format}，" +
                "期望 \"$MIGRATION_PACKAGE_FORMAT\""
        }
        val schemaVersion = manifest.schemaVersion
        val expectedSections = MigrationSections.forSchemaVersion(schemaVersion)
            ?: return "不支持的迁移包 schemaVersion：$schemaVersion，" +
                "仅支持 $MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION、" +
                "$MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION、" +
                "$MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION 或 " +
                MIGRATION_PACKAGE_SCHEMA_VERSION
        val label = "v$schemaVersion"
        val optionalSections = if (schemaVersion >= MIGRATION_PACKAGE_SCHEMA_VERSION) {
            MigrationSections.OPTIONAL_V4.toSet()
        } else {
            emptySet()
        }
        val missing = expectedSections.filterNot { it in sections || it in optionalSections }
        if (missing.isNotEmpty()) {
            return "$label 迁移包缺少数据段：${missing.joinToString("、")}，无法还原完整备份"
        }
        val extra = sections.keys.filterNot { it in expectedSections }.sorted()
        if (extra.isNotEmpty()) {
            return "$label 迁移包包含数据段列表之外的数据段：${extra.joinToString("、")}，" +
                "不能当作 $label 备份还原"
        }
        if (manifest.checksums.keys != sections.keys) {
            return "迁移包 checksums 与 sections 的数据段必须完全一致"
        }
        val checksumMismatches = MigrationChecksums.verify(sections, manifest.checksums)
        if (checksumMismatches.isNotEmpty()) {
            return "数据段校验和不匹配：${checksumMismatches.joinToString("、")}"
        }
        manifest.dataSummary.validateAgainst(sections, schemaVersion)?.let { return it }
        for (section in optionalSections) {
            // Tickets 24, 26 & 28 restore pronunciationTargets, pendingPronunciations,
            // pronunciationPacks, pronunciationRecordings and pronunciationLinks.
            // Dictionary package receipts stay reserved for a later ticket.
            if (section == MigrationSections.PRONUNCIATION_TARGETS ||
                section == MigrationSections.PENDING_PRONUNCIATIONS ||
                section == MigrationSections.PRONUNCIATION_PACKS ||
                section == MigrationSections.PRONUNCIATION_RECORDINGS ||
                section == MigrationSections.PRONUNCIATION_LINKS
            ) continue
            val count = manifest.dataSummary.countFor(section) ?: 0
            if (count > 0) {
                return "此备份包含当前版本尚不能还原的发音数据段 '$section'，请更新应用后再导入"
            }
        }
        if (packageValue.isEmpty()) {
            return "迁移包为空，无法导入：请重新导出包含数据的备份"
        }
        return null
    }

    private fun decodeSnapshot(packageValue: MigrationPackage): MigrationImportSnapshot {
        val sections = packageValue.sections
        val schemaVersion = packageValue.manifest.schemaVersion
        val legacy = schemaVersion == MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION
        val tracks = MigrationTrackExport.decodeTracks(
            section(sections, MigrationSections.TRACKS),
            schemaVersion,
        )
        val lyricVersions = if (legacy) {
            tracks.map(::legacyVersionOf)
        } else {
            MigrationTrackExport.decodeLyricVersions(
                section(sections, MigrationSections.LYRIC_VERSIONS),
            )
        }
        val lines = MigrationTrackExport.decodeLyricLines(
            section(sections, MigrationSections.LYRIC_LINES),
            schemaVersion,
        )
        val lexemeSnapshot = MigrationLexemeExport.decodeSnapshot(sections, schemaVersion)
        val review = MigrationReviewExport.decodeSnapshot(sections)
        val grammar = MigrationGrammarExport.decodeSnapshot(sections, schemaVersion)
        val userContent = MigrationUserContentExport.decodeSnapshot(sections)
        val practiceClips = if (legacy) {
            emptyList()
        } else {
            MigrationPracticeClipExport.decodeSnapshot(sections).clips
        }
        val audio = MigrationAudioExport.decodeSection(sections)
        val vocabulary = MigrationVocabularyExport.decodeSnapshot(
            sections = sections,
            schemaVersion = schemaVersion,
            lexemeUuids = lexemeSnapshot.lexemes.map { it.externalUuid }.toSet(),
        )
        return MigrationImportSnapshot(
            packageValue = packageValue,
            tracks = tracks,
            lyricLines = lines,
            lexemes = lexemeSnapshot.lexemes,
            occurrences = lexemeSnapshot.occurrences,
            languagePacks = lexemeSnapshot.languagePacks,
            reviewStates = review.states,
            reviewEvents = review.events,
            grammarPacks = grammar.packs,
            userContent = userContent.entries,
            audioFiles = audio,
            lyricVersions = lyricVersions,
            unboundGrammarMarkers = grammar.unboundMarkers,
            practiceClips = practiceClips,
            vocabularySettings = vocabulary.settings,
            vocabularyGroups = vocabulary.groups,
            vocabularyMemberships = vocabulary.memberships,
            vocabularyEntries = vocabulary.entries,
            studyPreferences = vocabulary.studyPreferences,
            pronunciationTargets = sections[MigrationSections.PRONUNCIATION_TARGETS]
                ?.let(MigrationPronunciationTargets::decodeSection)
                ?: emptyList(),
            pendingPronunciations = sections[MigrationSections.PENDING_PRONUNCIATIONS]
                ?.let(MigrationPendingPronunciations::decodeSection)
                ?: emptyList(),
            pronunciationPacks = sections[MigrationSections.PRONUNCIATION_PACKS]
                ?.let(MigrationPronunciationPacks::decodeSection)
                ?: emptyList(),
            pronunciationRecordings = sections[MigrationSections.PRONUNCIATION_RECORDINGS]
                ?.let(MigrationPronunciationRecordings::decodeSection)
                ?: emptyList(),
            pronunciationLinks = sections[MigrationSections.PRONUNCIATION_LINKS]
                ?.let(MigrationPronunciationLinks::decodeSection)
                ?: emptyList(),
        )
    }

    /**
     * v1 has no version rows. Normalization synthesizes exactly the same LEGACY
     * version the in-place upgrade creates: UUID = Song UUID, label 原有歌词,
     * LEGACY rule, language copied from the Song, translations visible, no
     * source, fingerprint, translation or clip data.
     */
    private fun legacyVersionOf(track: ExportedTrack): ExportedLyricVersion =
        ExportedLyricVersion(
            trackUuid = track.externalUuid,
            versionUuid = track.externalUuid,
            displayName = LEGACY_LYRIC_VERSION_DISPLAY_NAME,
            fileName = null,
            primaryLanguage = track.primaryLanguage,
            isMixedLanguage = track.isMixedLanguage,
            splitRule = LEGACY_LYRIC_SPLIT_RULE,
            separator = null,
            contentFingerprint = null,
            createdAt = track.createdAt,
            sourceText = null,
        )

    private fun section(sections: Map<String, String>, name: String): String =
        sections[name] ?: throw IllegalArgumentException("迁移包缺少数据段 '$name'，无法预览导入内容")

    private fun emptySnapshot(packageValue: MigrationPackage) = MigrationImportSnapshot(
        packageValue = packageValue,
        tracks = emptyList(),
        lyricLines = emptyList(),
        lexemes = emptyList(),
        occurrences = emptyList(),
        languagePacks = emptyList(),
        reviewStates = emptyList(),
        reviewEvents = emptyList(),
        grammarPacks = emptyList(),
        userContent = emptyList(),
        audioFiles = emptyList(),
        lyricVersions = emptyList(),
        unboundGrammarMarkers = emptyList(),
        practiceClips = emptyList(),
    )

    /**
     * Rows that reference an identity the package itself does not contain are
     * unusable: importing them would either drop the row or attach it to an
     * unrelated local song. This check is about references, not content: a
     * strange title or an empty explanation is data and is preserved verbatim.
     */
    private fun structuralRejection(snapshot: MigrationImportSnapshot): String? =
        MigrationPackageValidation.rejection(
            MigrationPackageValidation.Content(
                tracks = snapshot.tracks,
                lyricVersions = snapshot.lyricVersions,
                lyricLines = snapshot.lyricLines,
                lexemes = snapshot.lexemes,
                occurrences = snapshot.occurrences,
                languagePacks = snapshot.languagePacks,
                reviewStates = snapshot.reviewStates,
                reviewEvents = snapshot.reviewEvents,
                grammarPacks = snapshot.grammarPacks,
                unboundGrammarMarkers = snapshot.unboundGrammarMarkers,
                practiceClips = snapshot.practiceClips,
                userContent = snapshot.userContent,
                audioFiles = snapshot.audioFiles,
                vocabularySettings = snapshot.vocabularySettings,
                vocabularyGroups = snapshot.vocabularyGroups,
                vocabularyMemberships = snapshot.vocabularyMemberships,
                vocabularyEntries = snapshot.vocabularyEntries,
                studyPreferences = snapshot.studyPreferences,
                vocabularyRequired = snapshot.packageValue.manifest.schemaVersion >
                    MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION,
                schemaVersion = snapshot.packageValue.manifest.schemaVersion,
            ),
        )

    /**
     * A package with two rows claiming one stable id is not "merged": the
     * learner sees the collision and can only cancel. The raw section text is
     * scanned before the strict codecs, so a duplicate no longer degrades into
     * an unhelpful parse failure.
     */
    private fun duplicatesInPackage(
        sections: Map<String, String>,
        schemaVersion: Int,
    ): List<MigrationImportConflict> {
        val conflicts = mutableListOf<MigrationImportConflict>()
        fun scan(sectionName: String, label: String, read: (JsonValue.Obj) -> String?) {
            val text = sections[sectionName] ?: return
            val ids = runCatching {
                Json.parse(text).asArray(sectionName).mapNotNull { node ->
                    (node as? JsonValue.Obj)?.let(read)
                }
            }.getOrNull() ?: return
            ids.groupingBy { it }.eachCount()
                .filterValues { it > 1 }
                .keys
                .sorted()
                .forEach { id ->
                    conflicts += MigrationImportConflict(
                        kind = MigrationImportConflictKind.DUPLICATE_ID_IN_PACKAGE,
                        identity = id,
                        detail = "$label 中稳定身份 $id 出现多次，不能任选一条导入",
                        blocking = true,
                    )
                }
        }
        fun JsonValue.Obj.text(key: String): String? = (entries[key] as? JsonValue.Str)?.value

        scan(MigrationSections.TRACKS, "歌曲") { it.text("externalUuid") }
        if (schemaVersion != MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION) {
            scan(MigrationSections.LYRIC_VERSIONS, "歌词版本") { it.text("versionUuid") }
            scan(MigrationSections.PRACTICE_CLIPS, "练习片段") { it.text("externalUuid") }
        }
        scan(MigrationSections.LEXEMES, "词条") { it.text("externalUuid") }
        scan(MigrationSections.REVIEW_STATES, "复习状态") { it.text("lexemeUuid") }
        scan(MigrationSections.REVIEW_EVENTS, "复习事件") { it.text("externalUuid") }
        scan(MigrationSections.USER_CONTENT, "用户内容") { it.text("externalUuid") }
        scan(MigrationSections.GRAMMAR_PACKS, "Grammar Pack") { obj ->
            val metadata = obj.entries["metadata"] as? JsonValue.Obj ?: return@scan null
            val track = metadata.text("trackExternalUuid") ?: return@scan null
            if (schemaVersion == MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION) {
                track
            } else {
                val version = metadata.text("versionUuid")
                    ?: return@scan "$track|缺少versionUuid"
                "$track|$version"
            }
        }
        scan(MigrationSections.PRONUNCIATION_PACKS, "发音包") { it.text("packUuid") }
        scan(MigrationSections.PRONUNCIATION_RECORDINGS, "发音录音") { it.text("recordingUuid") }
        scan(MigrationSections.PRONUNCIATION_LINKS, "发音关联") { obj ->
            val lexeme = obj.text("lexemeExternalUuid")
            val source = obj.text("dictionarySource")
            val recording = obj.text("recordingUuid")
            if ((lexeme == null && source == null) || recording == null) {
                "$lexeme|$source|缺少recordingUuid"
            } else {
                "$lexeme|$source|${obj.text("language")}|${obj.text("normalizedForm")}|$recording"
            }
        }
        return conflicts
    }

    /**
     * Every track that has audio in the package gets a state; a track whose
     * locator simply could not be copied is still shown, never dropped.
     */
    private fun audioPreview(
        snapshot: MigrationImportSnapshot,
        verified: MigrationPackageVerification.Verified,
        policy: MigrationMediaPolicy,
    ): List<MigrationAudioImportItem> {
        val verifiedEntries = verified.audioEntries.associateBy { it.entryName }
        val byTrack = snapshot.audioFiles.associateBy { it.trackUuid }
        val items = snapshot.tracks.mapNotNull { track ->
            val file = byTrack[track.externalUuid]
            if (file == null) {
                if (track.mediaSources.isEmpty()) return@mapNotNull null
                MigrationAudioImportItem(
                    trackUuid = track.externalUuid,
                    state = MigrationAudioImportState.RELINK_REQUIRED,
                    reason = if (policy == MigrationMediaPolicy.METADATA_ONLY) {
                        "仅元数据导出：本机原音频路径不可移植，导入后需要重新关联"
                    } else {
                        "备份包没有这首歌的音频记录，导入后需要重新关联"
                    },
                    entryName = null,
                )
            } else if (file.status == MigrationAudioExport.INCLUDED &&
                file.entryName?.let { verifiedEntries.containsKey(it) } == true
            ) {
                MigrationAudioImportItem(
                    trackUuid = track.externalUuid,
                    state = MigrationAudioImportState.PACKED,
                    reason = null,
                    entryName = file.entryName,
                )
            } else {
                MigrationAudioImportItem(
                    trackUuid = track.externalUuid,
                    state = MigrationAudioImportState.RELINK_REQUIRED,
                    reason = file.reason ?: "音频未包含在包中，导入后需要重新关联",
                    entryName = null,
                )
            }
        }
        return items
    }

    private fun previewOf(
        verified: MigrationPackageVerification.Verified,
        conflicts: List<MigrationImportConflict>,
        audio: List<MigrationAudioImportItem>,
        occurrenceAssignments: List<MigrationOccurrenceAssignment> = emptyList(),
        pronunciationMedia: MigrationPronunciationMediaPreview = MigrationPronunciationMediaPreview(),
    ): MigrationImportPreview = MigrationImportPreview(
        exportedAt = verified.packageValue.manifest.exportedAt,
        appVersionName = verified.packageValue.manifest.appVersionName,
        appVersionCode = verified.packageValue.manifest.appVersionCode,
        schemaVersion = verified.packageValue.manifest.schemaVersion,
        mediaPolicy = verified.packageValue.manifest.mediaPolicy,
        summary = verified.packageValue.manifest.dataSummary,
        conflicts = conflicts,
        audio = audio,
        verifiedSections = verified.sections,
        verifiedAudioEntries = verified.audioEntries,
        occurrenceAssignments = occurrenceAssignments,
        pronunciationMedia = pronunciationMedia,
    )

    /**
     * Every `mediaIncluded` recording must have one verified pronunciation
     * archive entry whose digest matches the recorded content SHA-256, and no
     * pronunciation entry may exist without such a recording. This guarantees
     * that media staged before applying the graph is authentic and complete.
     */
    private fun pronunciationMediaRejection(
        snapshot: MigrationImportSnapshot,
        verified: MigrationPackageVerification.Verified,
    ): String? {
        val recordings = snapshot.pronunciationRecordings.associateBy { it.recordingUuid }
        val entries = snapshot.audioFiles
            .filter { it.sourceKind == MigrationPronunciationMedia.SOURCE_KIND }
        val verifiedByName = verified.audioEntries.associateBy { it.entryName }
        for (entry in entries) {
            val recording = recordings[entry.trackUuid]
                ?: return "发音媒体条目 ${entry.entryName} 没有对应的录音记录"
            if (entry.status != MigrationAudioExport.INCLUDED ||
                entry.sha256 != recording.contentSha256 ||
                entry.byteSize != recording.byteSize
            ) {
                return "发音媒体条目 ${entry.entryName} 与录音记录的校验信息不一致"
            }
            if (verifiedByName[entry.entryName]?.sha256 != recording.contentSha256) {
                return "发音媒体条目 ${entry.entryName} 缺少已校验的字节内容"
            }
        }
        val includedUuids = entries.map { it.trackUuid }.toSet()
        val missing = snapshot.pronunciationRecordings.filter { it.mediaIncluded && it.recordingUuid !in includedUuids }
        if (missing.isNotEmpty()) {
            return "发音录音 ${missing.first().recordingUuid} 声明包含音频，但备份包中缺少对应条目"
        }
        return null
    }

    private fun pronunciationMediaPreview(
        snapshot: MigrationImportSnapshot,
        verified: MigrationPackageVerification.Verified,
    ): MigrationPronunciationMediaPreview {
        val verifiedByName = verified.audioEntries.associateBy { it.entryName }
        val includedByRecording = snapshot.audioFiles
            .filter { it.sourceKind == MigrationPronunciationMedia.SOURCE_KIND }
            .associate { it.trackUuid to it.entryName }
        var packedPersonal = 0L
        var packedPack = 0L
        var missingPersonal = 0
        var missingPack = 0
        var personal = 0
        var packRecordings = 0
        for (row in snapshot.pronunciationRecordings) {
            val size = includedByRecording[row.recordingUuid]
                ?.let { verifiedByName[it]?.byteSize }
                ?: 0L
            if (row.packUuid == null) {
                personal++
                if (size > 0L) packedPersonal += size else missingPersonal++
            } else {
                packRecordings++
                if (size > 0L) packedPack += size else missingPack++
            }
        }
        return MigrationPronunciationMediaPreview(
            personalRecordings = personal,
            packCount = snapshot.pronunciationPacks.size,
            packRecordings = packRecordings,
            packedPersonalBytes = packedPersonal,
            packedPackBytes = packedPack,
            missingPersonalMedia = missingPersonal,
            missingPackMedia = missingPack,
        )
    }
}
