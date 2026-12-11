package com.lyricautopsy.app.migration

import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonValue

/**
 * Builds T17's import preview from a package that has **already** passed
 * [MigrationPackageVerifier]. This object never sees a database handle: local
 * identity is supplied as a plain [MigrationImportLibrarySnapshot], so "the
 * preview did not write anything" is a property of the type, not a promise.
 *
 * Every section is read with the same T16 codecs the exporter wrote, so a
 * preview cannot invent a row the confirm step would later fail to find.
 * The one deliberate exception is a package with duplicate stable ids inside
 * itself: T16's section codecs throw on those, but T17 must *show* them as a
 * blocking conflict instead of hiding them behind a generic parse error.
 */
object MigrationImportReader {
    /** Reads a verified package; a rejection names the section that cannot be trusted. */
    fun read(
        verified: MigrationPackageVerification.Verified,
        local: MigrationImportLibrarySnapshot,
    ): MigrationImportRead {
        val packageValue = verified.packageValue
        val sections = packageValue.sections
        val duplicateConflicts = duplicatesInPackage(sections)

        val decoded = runCatching { decodeSnapshot(packageValue) }
        if (decoded.isFailure) {
            if (duplicateConflicts.isNotEmpty()) {
                // The duplicate rows are already visible as a blocking conflict;
                // cancel is the only legal action, so no typed rows are needed.
                return MigrationImportRead.Ready(
                    preview = previewOf(verified, duplicateConflicts, audio = emptyList()),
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

        val audio = audioPreview(snapshot, verified, packageValue.manifest.mediaPolicy)
        val conflicts = duplicateConflicts + libraryConflicts(snapshot, local)
        return MigrationImportRead.Ready(
            preview = previewOf(verified, conflicts, audio),
            snapshot = snapshot,
        )
    }

    private fun decodeSnapshot(packageValue: MigrationPackage): MigrationImportSnapshot {
        val sections = packageValue.sections
        val tracks = MigrationTrackExport.decodeTracks(section(sections, MigrationSections.TRACKS))
        val lines = MigrationTrackExport.decodeLyricLines(section(sections, MigrationSections.LYRIC_LINES))
        val lexemeSnapshot = MigrationLexemeExport.decodeSnapshot(sections)
        val review = MigrationReviewExport.decodeSnapshot(sections)
        val grammar = MigrationGrammarExport.decodeSnapshot(sections)
        val userContent = MigrationUserContentExport.decodeSnapshot(sections)
        val audio = MigrationAudioExport.decodeSection(sections)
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
        )
    }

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
    )

    /**
     * Rows that reference an identity the package itself does not contain are
     * unusable: importing them would either drop the row or attach it to an
     * unrelated local song. This check is about references, not content: a
     * strange title or an empty explanation is data and is preserved verbatim.
     */
    private fun structuralRejection(snapshot: MigrationImportSnapshot): String? {
        val trackUuids = snapshot.tracks.map { it.externalUuid }.toSet()
        if (trackUuids.size != snapshot.tracks.size) {
            return "迁移包内歌曲 externalUuid 重复，无法确定以哪一首为准"
        }
        if (snapshot.tracks.any { it.externalUuid.isBlank() }) {
            return "迁移包内歌曲缺少 externalUuid，无法保持稳定身份"
        }
        val fingerprints = snapshot.tracks.map { it.sourceFingerprint }
        if (fingerprints.any { it.isBlank() }) {
            return "迁移包内歌曲缺少 sourceFingerprint，无法保持内容指纹"
        }
        if (fingerprints.toSet().size != fingerprints.size) {
            return "迁移包内歌曲 sourceFingerprint 重复，无法区分不同歌曲"
        }
        val lineKeys = snapshot.lyricLines.map { it.trackUuid to it.lineKey }
        if (lineKeys.toSet().size != lineKeys.size) {
            return "迁移包内歌词行的稳定 lineKey 重复"
        }
        snapshot.lyricLines.firstOrNull { it.trackUuid !in trackUuids }?.let {
            return "歌词行 ${it.lineKey} 引用了包内不存在的歌曲 ${it.trackUuid}"
        }
        val lexemeUuids = snapshot.lexemes.map { it.externalUuid }.toSet()
        snapshot.occurrences.firstOrNull { it.lexemeUuid !in lexemeUuids }?.let {
            return "出现位置引用了包内不存在的词条 ${it.lexemeUuid}"
        }
        snapshot.occurrences.firstOrNull { (it.trackUuid to it.lineKey) !in lineKeys.toSet() }?.let {
            return "出现位置引用了包内不存在的歌词行 ${it.trackUuid}/${it.lineKey}"
        }
        snapshot.grammarPacks.firstOrNull { it.metadata.trackExternalUuid !in trackUuids }?.let {
            return "语法提示引用了包内不存在的歌曲 ${it.metadata.trackExternalUuid}"
        }
        snapshot.audioFiles.firstOrNull { it.trackUuid !in trackUuids }?.let {
            return "音频记录引用了包内不存在的歌曲 ${it.trackUuid}"
        }
        return null
    }

    /**
     * A package with two rows claiming one stable id is not "merged": the
     * learner sees the collision and can only cancel. The raw section text is
     * scanned before the strict codecs, so a duplicate no longer degrades into
     * an unhelpful parse failure.
     */
    private fun duplicatesInPackage(sections: Map<String, String>): List<MigrationImportConflict> {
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
        scan(MigrationSections.LEXEMES, "词条") { it.text("externalUuid") }
        scan(MigrationSections.REVIEW_STATES, "复习状态") { it.text("lexemeUuid") }
        scan(MigrationSections.REVIEW_EVENTS, "复习事件") { it.text("externalUuid") }
        scan(MigrationSections.USER_CONTENT, "用户内容") { it.text("externalUuid") }
        scan(MigrationSections.GRAMMAR_PACKS, "Grammar Pack") {
            (it.entries["metadata"] as? JsonValue.Obj)?.text("trackExternalUuid")
        }
        return conflicts
    }

    /** Conflicts between the package and the library; MERGE/REPLACE resolve these. */
    private fun libraryConflicts(
        snapshot: MigrationImportSnapshot,
        local: MigrationImportLibrarySnapshot,
    ): List<MigrationImportConflict> {
        val conflicts = mutableListOf<MigrationImportConflict>()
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
        snapshot.lexemes.forEach { lexeme ->
            if (lexeme.externalUuid in local.lexemeUuids) {
                conflicts += MigrationImportConflict(
                    kind = MigrationImportConflictKind.LEXEME_UUID_EXISTS,
                    identity = lexeme.externalUuid,
                    detail = "词条 ${lexeme.displayForm} 的 UUID ${lexeme.externalUuid} 已在本机存在",
                )
            } else if (lexeme.language to lexeme.normalizedForm in local.lexemeHeadForms) {
                conflicts += MigrationImportConflict(
                    kind = MigrationImportConflictKind.LEXEME_HEAD_FORM_COLLISION,
                    identity = lexeme.externalUuid,
                    detail = "词条 ${lexeme.normalizedForm} 在本机已有相同语言与词形但 UUID 不同，不能自动合并",
                    blocking = true,
                )
            }
        }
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
        snapshot.grammarPacks.forEach { pack ->
            val uuid = pack.metadata.trackExternalUuid
            if (uuid in local.grammarPackTrackUuids) {
                conflicts += MigrationImportConflict(
                    kind = MigrationImportConflictKind.GRAMMAR_PACK_EXISTS,
                    identity = uuid,
                    detail = "歌曲 $uuid 的 Grammar Pack 已在本机存在",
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
    )
}
