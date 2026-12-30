package com.lyricautopsy.app.migration

import com.lyricautopsy.app.usercontent.MAX_JSON_CHARS
import javax.inject.Inject

/**
 * Identity of the build that produced a package, recorded in the Manifest as
 * `appVersionName` / `appVersionCode`.
 *
 * It is a plain value object rather than a read of `BuildConfig` at the use
 * site: production injects the real build identity once, while a unit test can
 * pin its own values and assert the exact bytes. A package that cannot say
 * which app version wrote it cannot be triaged when a restore misbehaves.
 */
data class MigrationAppIdentity(
    val versionName: String,
    val versionCode: Long,
)

/**
 * A fully assembled package that has **not** been written anywhere yet.
 *
 * [packageText] is the canonical JSON document (Manifest plus every data
 * section); it already passed [MigrationManifestCodec.encode], so every section
 * carries a checksum and the summary counts agree with the arrays. [audio] holds
 * the `audioFiles` records together with the files a ZIP container still has to
 * copy; it is empty in metadata-only mode because the packager is never called.
 */
data class MigrationPackageAssembly(
    val packageText: String,
    val packageValue: MigrationPackage,
    val audio: MigrationAudioCollection,
)

/** Result of assembling; [Rejected] always carries a learner-facing Chinese reason. */
sealed interface MigrationPackageAssemblyResult {
    data class Ready(val assembly: MigrationPackageAssembly) : MigrationPackageAssemblyResult
    data class Rejected(val reason: String) : MigrationPackageAssemblyResult
}

/**
 * Builds the **complete** migration package from every read-only export seam.
 *
 * Before T16.8 each section codec was exercised on its own; this is the single
 * place where the whole document is put together, so "every data section can be
 * verified" is structural rather than a per-ticket promise:
 *
 * - All canonical sections are always written, even when empty, in
 *   [MigrationSections.ALL] order, and each one gets its own SHA-256.
 * - Summary counts are derived from the section text, never declared by hand,
 *   so the Manifest cannot disagree with what it describes.
 * - `schemaVersion`, `format`, `exportedAt`, `appVersionName` and
 *   `appVersionCode` are filled from the package contract, the injected clock
 *   and the injected build identity — the provenance a reader displays before
 *   importing.
 * - The final document goes through [MigrationManifestCodec.encode], so an
 *   empty library or any self-inconsistent section is refused *before* a file
 *   is created.
 *
 * The assembler only reads: the sources are read-only seams, the audio packager
 * opens files for reading, and nothing is written until the caller hands
 * [MigrationPackageAssembly] to the ZIP/SAF layer (T16.9).
 */
class MigrationPackageAssembler @Inject constructor(
    private val tracks: MigrationTrackExportSource,
    private val lexemes: MigrationLexemeExportSource,
    private val userContent: MigrationUserContentExportSource,
    private val review: MigrationReviewExportSource,
    private val grammar: MigrationGrammarExportSource,
    private val audio: MigrationAudioPackager,
    private val appIdentity: MigrationAppIdentity,
    @MigrationExportClock private val now: () -> Long,
    private val practiceClips: MigrationPracticeClipExportSource =
        EmptyPracticeClipExportSource,
    private val vocabulary: MigrationVocabularyExportSource =
        EmptyMigrationVocabularyExportSource,
    private val pronunciationTargets: MigrationPronunciationTargetExportSource =
        EmptyMigrationPronunciationTargetExportSource,
    private val pendingPronunciations: MigrationPendingPronunciationExportSource =
        EmptyMigrationPendingPronunciationExportSource,
    private val pronunciationMedia: MigrationPronunciationMediaExportSource =
        EmptyMigrationPronunciationMediaExportSource,
) {
    /**
     * Reads every source once and returns the complete package.
     *
     * A source that refuses to export (an orphan row, a duplicated identity, a
     * rating the app cannot resolve) throws its own `Migration*ExportRejection`;
     * it is deliberately not caught here, because those reasons are already
     * learner-facing and T16.9 shows them as a retryable failure.
     */
    suspend fun assemble(
        policy: MigrationMediaPolicy,
        includeDictionaries: Boolean = true,
        onProgress: (label: String, completed: Int, total: Int) -> Unit = { _, _, _ -> },
        isCancelled: () -> Boolean = { false },
        pronunciationOptions: MigrationPronunciationExportOptions = MigrationPronunciationExportOptions(),
    ): MigrationPackageAssemblyResult {
        fun checkpoint(label: String, completed: Int, total: Int) {
            if (isCancelled()) throw MigrationExportCancelled()
            onProgress(label, completed, total)
            if (isCancelled()) throw MigrationExportCancelled()
        }

        checkpoint("正在检查音频来源", 0, 8)
        val audioCollection = audio.collect(
            policy = policy,
            onProgress = { label, completed, total ->
                checkpoint(label, completed, total)
            },
            isCancelled = isCancelled,
        )
        checkpoint("正在读取歌曲与歌词", 1, 8)
        val trackSnapshot = tracks.snapshot()
        val trackSections = MigrationTrackExport.sectionsOf(trackSnapshot)
        checkpoint("正在读取词条与出现位置", 2, 8)
        val lexemeSnapshot = lexemes.snapshot()
        val lexemeSections = MigrationLexemeExport.sectionsOf(lexemeSnapshot)
        checkpoint("正在读取复习状态与事件", 3, 8)
        val reviewSnapshot = review.snapshot()
        val reviewSections = MigrationReviewExport.sectionsOf(reviewSnapshot)
        checkpoint("正在读取 Grammar Pack", 4, 8)
        val grammarSnapshot = grammar.snapshot()
        val grammarSections = MigrationGrammarExport.sectionsOf(grammarSnapshot)
        checkpoint("正在读取笔记与覆盖层", 5, 8)
        val userSnapshot = userContent.snapshot()
        val userSections = MigrationUserContentExport.sectionsOf(userSnapshot)
        val practiceSnapshot = practiceClips.snapshot()
        val practiceSections = MigrationPracticeClipExport.sectionsOf(practiceSnapshot)
        checkpoint("正在读取词汇与学习设置", 6, 8)
        val vocabularySnapshot = vocabulary.snapshot(includeDictionaries)
        val vocabularySections = MigrationVocabularyExport.sectionsOf(vocabularySnapshot)
        checkpoint("正在整理数据段", 7, 8)
        val pronunciationCollection = pronunciationMedia.snapshot(pronunciationOptions, isCancelled)
        val combinedAudio = MigrationAudioCollection(
            entries = audioCollection.entries + pronunciationCollection.audioEntries,
            included = audioCollection.included + pronunciationCollection.includedAudio,
            estimate = audioCollection.estimate,
        )

        // Cross-section parent chains are proven before a package is even
        // encoded, so export and import enforce the same identity contract.
        MigrationPackageValidation.rejection(
            MigrationPackageValidation.Content(
                tracks = trackSnapshot.tracks,
                lyricVersions = trackSnapshot.lyricVersions,
                lyricLines = trackSnapshot.lyricLines,
                lexemes = lexemeSnapshot.lexemes,
                occurrences = lexemeSnapshot.occurrences,
                languagePacks = lexemeSnapshot.languagePacks,
                reviewStates = reviewSnapshot.states,
                reviewEvents = reviewSnapshot.events,
                grammarPacks = grammarSnapshot.packs,
                unboundGrammarMarkers = grammarSnapshot.unboundMarkers,
                practiceClips = practiceSnapshot.clips,
                userContent = userSnapshot.entries,
                audioFiles = combinedAudio.entries,
                vocabularySettings = vocabularySnapshot.settings,
                vocabularyGroups = vocabularySnapshot.groups,
                vocabularyMemberships = vocabularySnapshot.memberships,
                vocabularyEntries = vocabularySnapshot.entries,
                studyPreferences = vocabularySnapshot.studyPreferences,
                vocabularyRequired = true,
                schemaVersion = MIGRATION_PACKAGE_SCHEMA_VERSION,
            ),
        )?.let { return MigrationPackageAssemblyResult.Rejected(it) }

        // Tickets 24, 26 & 28: pronunciationTargets exports flag/note annotations,
        // pendingPronunciations exports literal requests, and the three media
        // sections export portable packs, recordings and links. Receipts stay
        // empty until their own ticket lands.
        val pronunciationTargetRows = pronunciationTargets.annotatedTargets()
        MigrationPronunciationTargets.rejectionReason(
            pronunciationTargetRows,
            allowedLexemeUuids = null,
        )?.let { return MigrationPackageAssemblyResult.Rejected(it) }
        val pendingPronunciationRows = pendingPronunciations.pendingRequests()
        MigrationPendingPronunciations.rejectionReason(pendingPronunciationRows)
            ?.let { return MigrationPackageAssemblyResult.Rejected(it) }
        val optionalSections = linkedMapOf<String, String>().apply {
            MigrationSections.OPTIONAL_V4.forEach { section ->
                put(
                    section,
                    when (section) {
                        MigrationSections.PRONUNCIATION_TARGETS ->
                            MigrationPronunciationTargets.encodeSection(pronunciationTargetRows)
                        MigrationSections.PENDING_PRONUNCIATIONS ->
                            MigrationPendingPronunciations.encodeSection(pendingPronunciationRows)
                        MigrationSections.PRONUNCIATION_PACKS ->
                            MigrationPronunciationPacks.encodeSection(pronunciationCollection.packs)
                        MigrationSections.PRONUNCIATION_RECORDINGS ->
                            MigrationPronunciationRecordings.encodeSection(pronunciationCollection.recordings)
                        MigrationSections.PRONUNCIATION_LINKS ->
                            MigrationPronunciationLinks.encodeSection(pronunciationCollection.links)
                        else -> "[]"
                    },
                )
            }
        }
        val parts = listOf(
            trackSections,
            lexemeSections,
            reviewSections,
            grammarSections,
            practiceSections,
            userSections,
            vocabularySections,
            MigrationAudioExport.sectionsOf(combinedAudio.entries),
            optionalSections,
        )

        val merged = linkedMapOf<String, String>()
        for (part in parts) {
            for ((section, text) in part) {
                if (merged.put(section, text) != null) {
                    return MigrationPackageAssemblyResult.Rejected(
                        "数据段 '$section' 被多个导出源重复生成，无法确定以哪一份为准",
                    )
                }
            }
        }

        // A complete backup always carries every canonical section, even when
        // the array is empty. That is what gives each section a checksum and a
        // count a reader can verify instead of guessing what is missing.
        val missing = MigrationSections.ALL.filterNot { it in merged }
        if (missing.isNotEmpty()) {
            return MigrationPackageAssemblyResult.Rejected(
                "迁移包缺少数据段：${missing.joinToString("、")}，" +
                    "为避免写出不完整的备份，本次导出被拒绝",
            )
        }
        val sections = LinkedHashMap<String, String>(MigrationSections.ALL.size).apply {
            MigrationSections.ALL.forEach { put(it, merged.getValue(it)) }
        }

        for ((section, text) in sections) {
            if (text.length > MAX_JSON_CHARS) {
                return MigrationPackageAssemblyResult.Rejected(
                    "数据段 '$section' 超过大小上限（$MAX_JSON_CHARS 字符），" +
                        "为避免写出无法读取的备份，本次导出被拒绝，不会截断或裁剪原始内容",
                )
            }
        }
        checkpoint("正在生成摘要与校验和", 8, 8)
        val summary = MigrationDataSummary.fromSections(sections)
            ?: return MigrationPackageAssemblyResult.Rejected(
                "无法从数据段推导摘要计数：每个数据段都必须是合法 JSON 数组",
            )

        val packageValue = MigrationPackage(
            manifest = MigrationManifest(
                exportedAt = now(),
                appVersionName = appIdentity.versionName,
                appVersionCode = appIdentity.versionCode,
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary,
                mediaPolicy = policy,
                schemaVersion = MIGRATION_PACKAGE_SCHEMA_VERSION,
            ),
            sections = sections,
        )

        return when (val encoded = MigrationManifestCodec.encode(packageValue)) {
            is MigrationPackageEncode.Valid -> MigrationPackageAssemblyResult.Ready(
                MigrationPackageAssembly(
                    packageText = encoded.text,
                    packageValue = packageValue,
                    audio = combinedAudio,
                ),
            )
            is MigrationPackageEncode.Rejected -> MigrationPackageAssemblyResult.Rejected(
                encoded.reason,
            )
        }
    }
}
