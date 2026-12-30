package com.lyricautopsy.app.migration

/**
 * T17's import-side contract.
 *
 * The three decisions a learner may make after a preview are deliberately
 * modelled as three values: [MigrationImportMode.MERGE],
 * [MigrationImportMode.REPLACE] and an explicit cancel (no confirm call at all).
 * Nothing here touches Room: the preview is built from a package that has
 * already passed [MigrationPackageVerifier], plus a plain snapshot of the local
 * identities. That keeps "preview never writes" provable in a unit test.
 */

/** How an incoming row is applied when the same stable identity exists locally. */
enum class MigrationImportMode(val label: String) {
    /** Keep the local row byte-for-byte; add only identities that are absent. */
    MERGE("合并：保留本机已有数据，只补充新内容"),
    /** The package is authoritative for conflicting rows; local ids stay put. */
    REPLACE("替换：本机已有内容以备份包为准"),
    ;

    companion object {
        fun fromStorageKey(key: String?): MigrationImportMode? =
            entries.firstOrNull { it.name == key }
    }
}

/** Why an incoming row cannot be applied without a learner's decision. */
enum class MigrationImportConflictKind {
    /** Two rows *inside the package* claim the same stable identity. */
    DUPLICATE_ID_IN_PACKAGE,
    /** The same track UUID is already in the library. */
    TRACK_UUID_EXISTS,
    /** Another local track already owns this source fingerprint. */
    TRACK_FINGERPRINT_COLLISION,
    /** The same lexeme UUID is already in the library. */
    LEXEME_UUID_EXISTS,
    /** Another local lexeme already owns (language, normalizedForm). */
    LEXEME_HEAD_FORM_COLLISION,
    /** The backup claims the recognition default for a group whose local default differs. */
    RECOGNITION_DEFAULT_CONFLICT,
    /** A review state for this lexeme already exists locally. */
    REVIEW_STATE_EXISTS,
    /** This review event UUID was already recorded locally. */
    REVIEW_EVENT_EXISTS,
    /** A Grammar Pack for this track already exists locally. */
    GRAMMAR_PACK_EXISTS,
    /** Learner content for this lexeme already exists locally. */
    USER_CONTENT_EXISTS,
    /** A practice clip with this stable UUID already exists locally. */
    PRACTICE_CLIP_EXISTS,
    /** A lyric version with this UUID already exists locally (identical content). */
    LYRIC_VERSION_EXISTS,
    /** This version UUID is already owned by a different local Song. */
    LYRIC_VERSION_FOREIGN_OWNER,
    /** Same version UUID locally, but the immutable source/lines differ. */
    LYRIC_VERSION_CONTENT_CONFLICT,
    /** Same content fingerprint but different stored immutable content. */
    LYRIC_VERSION_FINGERPRINT_COLLISION,
    /** Same lexeme UUID locally, but a different (language, form) identity. */
    LEXEME_IDENTITY_CONFLICT,
    /** Same practice clip UUID locally, but different snapshot/live content. */
    PRACTICE_CLIP_CONTENT_CONFLICT,
    /** Same clip snapshot, but the local live occurrence link changed. */
    PRACTICE_CLIP_LIVE_LINK_CHANGED,
    /** A legacy same-range occurrence collision exists at a position the package touches. */
    OCCURRENCE_RANGE_COLLISION,
    /**
     * The package assigns a different lexeme at a position already assigned
     * locally. Resolvable: the learner keeps the local link (default) or
     * explicitly adopts the backup assignment.
     */
    OCCURRENCE_ASSIGNMENT_CONFLICT,
    /** The package uses a schema version this build can read but cannot restore yet. */
    RESTORE_VERSION_NOT_SUPPORTED,
}

/**
 * One conflict shown in the preview.
 *
 * [blocking] means neither MERGE nor REPLACE may proceed: the two package rows
 * (or a UUID/fingerprint pair) cannot be reconciled without silently dropping
 * data. Non-blocking conflicts are the ones the chosen mode resolves.
 */
data class MigrationImportConflict(
    val kind: MigrationImportConflictKind,
    val identity: String,
    val detail: String,
    val blocking: Boolean = false,
)

/** What a learner decides for one lyric position whose assignment differs. */
enum class MigrationOccurrenceChoice {
    /** Keep the link this device already has; the default for every conflict. */
    KEEP_LOCAL,
    /** Explicitly adopt the backup's link at exactly this position. */
    USE_BACKUP,
}

/**
 * One portable lyric position where the backup and this library assign
 * different lexemes. The position (Song, version, line key, half-open UTF-16
 * range) is resolved first; the assigned UUIDs are compared only afterwards.
 */
data class MigrationOccurrenceAssignment(
    val position: OccurrencePosition,
    val localLexemeUuid: String,
    val localLexemeLabel: String,
    val localManuallyAssigned: Boolean,
    val backupLexemeUuid: String,
    val backupLexemeLabel: String,
    val backupManuallyAssigned: Boolean,
    /** Practice clips in the package whose live link sits at this position. */
    val clipCount: Int = 0,
    val defaultChoice: MigrationOccurrenceChoice = MigrationOccurrenceChoice.KEEP_LOCAL,
) {
    /** Both choices, local first, for the preview and the diagnostics list. */
    fun describe(): String {
        val localKind = if (localManuallyAssigned) "（手工关联）" else "（自动关联）"
        return "歌词位置 ${position.label()}：本机关联 $localLexemeLabel$localKind，" +
            "备份为 $backupLexemeLabel。默认保留本机关联，也可显式改用备份关联。"
    }
}

/** Whether this track's audio is really in the archive or needs a relink. */
enum class MigrationAudioImportState {
    /** An INCLUDED record whose bytes were matched to its SHA-256 by the verifier. */
    PACKED,
    /** Metadata-only export, MISSING or UNCOPYABLE: an explicit state, not an error. */
    RELINK_REQUIRED,
}

data class MigrationAudioImportItem(
    val trackUuid: String,
    val state: MigrationAudioImportState,
    /** Learner-facing explanation of why a relink is needed, or null when packed. */
    val reason: String?,
    /** Verified archive entry name, populated only for [MigrationAudioImportState.PACKED]. */
    val entryName: String?,
)

/** What the preview reports about pronunciation media and missing-file guidance. */
data class MigrationPronunciationMediaPreview(
    val personalRecordings: Int = 0,
    val packCount: Int = 0,
    val packRecordings: Int = 0,
    val packedPersonalBytes: Long = 0L,
    val packedPackBytes: Long = 0L,
    val missingPersonalMedia: Int = 0,
    val missingPackMedia: Int = 0,
) {
    val hasMissingMedia: Boolean get() = missingPersonalMedia > 0 || missingPackMedia > 0

    /** Shown before confirmation whenever media bytes were omitted. */
    fun reimportGuidance(): String = buildString {
        if (missingPersonalMedia > 0) {
            append("有 $missingPersonalMedia 个个人发音文件未包含在备份中；")
            append("已还原标签、顺序与默认选择，但在「管理发音」中替换或重新添加对应文件后才能播放。")
        }
        if (missingPackMedia > 0) {
            if (isNotEmpty()) append(" ")
            append("有 $missingPackMedia 条发音包录音未包含音频；")
            append("可在「发音库」中重新导入兼容资源包以恢复播放。")
        }
    }
}

/** The decoded, already-verified package in one value. No local ids are invented. */
data class MigrationImportSnapshot(
    val packageValue: MigrationPackage,
    val tracks: List<ExportedTrack>,
    val lyricLines: List<ExportedLyricLine>,
    val lexemes: List<ExportedLexeme>,
    val occurrences: List<ExportedOccurrence>,
    val languagePacks: List<ExportedLanguagePack>,
    val reviewStates: List<ExportedReviewState>,
    val reviewEvents: List<ExportedReviewEvent>,
    val grammarPacks: List<ExportedGrammarPack>,
    val userContent: List<ExportedUserContent>,
    val audioFiles: List<ExportedAudioFile>,
    val lyricVersions: List<ExportedLyricVersion> = emptyList(),
    val unboundGrammarMarkers: List<ExportedUnboundGrammarMarker> = emptyList(),
    val practiceClips: List<ExportedPracticeClip> = emptyList(),
    /** v3 portable vocabulary; v1/v2 packages normalize to empty defaults. */
    val vocabularySettings: List<ExportedVocabularySettings> = emptyList(),
    val vocabularyGroups: List<ExportedVocabularyGroup> = emptyList(),
    val vocabularyMemberships: List<ExportedVocabularyMembership> = emptyList(),
    val vocabularyEntries: List<ExportedVocabularyEntry> = emptyList(),
    val studyPreferences: List<ExportedStudyPreference> = emptyList(),
    /** v4 Ticket 24 portable flag/note rows; absent section normalizes to empty. */
    val pronunciationTargets: List<ExportedPronunciationTarget> = emptyList(),
    /** v4 Ticket 26 portable pending pronunciation requests; absent section normalizes to empty. */
    val pendingPronunciations: List<PortablePendingPronunciation> = emptyList(),
    /** v4 Ticket 28 portable pronunciation packs; absent section normalizes to empty. */
    val pronunciationPacks: List<ExportedPronunciationPack> = emptyList(),
    /** v4 Ticket 28 portable pronunciation recordings; absent section normalizes to empty. */
    val pronunciationRecordings: List<ExportedPronunciationRecording> = emptyList(),
    /** v4 Ticket 28 portable owner/recording links; absent section normalizes to empty. */
    val pronunciationLinks: List<ExportedPronunciationLink> = emptyList(),
)

/** A flat, read-only view of local identities, assembled by the data layer. */
data class MigrationImportLibrarySnapshot(
    val trackUuids: Set<String> = emptySet(),
    val activeVersionUuids: Map<String, String?> = emptyMap(),
    val trackFingerprints: Map<String, String> = emptyMap(),
    val lexemeUuids: Set<String> = emptySet(),
    val lexemeHeadForms: Set<Pair<String, String>> = emptySet(),
    val reviewStateLexemeUuids: Set<String> = emptySet(),
    val reviewEventUuids: Set<String> = emptySet(),
    val grammarPackTrackUuids: Set<String> = emptySet(),
    /** Version-scoped pack identities encoded as `trackUuid|versionUuid`. */
    val grammarPackScopes: Set<String> = emptySet(),
    val userContentLexemeUuids: Set<String> = emptySet(),
    val practiceClipUuids: Set<String> = emptySet(),
    /** Local clip content by stable UUID; compared directly with incoming clips. */
    val practiceClipContents: Map<String, ExportedPracticeClip> = emptyMap(),
    /** Identity `(language, normalizedForm)` for each locally known lexeme UUID. */
    val lexemeIdentities: Map<String, MigrationLexemeIdentity> = emptyMap(),
    /** Local written reading per lexeme UUID, used only to label a conflict choice. */
    val lexemeReadings: Map<String, String?> = emptyMap(),
    /** Local recognition default UUID per `(language, normalizedForm)` group. */
    val recognitionDefaults: Map<Pair<String, String>, String> = emptyMap(),
    /** Lexeme UUIDs assigned at each local occurrence position. */
    val occurrencePositions: Map<OccurrencePosition, Set<String>> = emptyMap(),
    /** True when every local row at that position carries a manual assignment. */
    val occurrenceManualAssignments: Map<OccurrencePosition, Boolean> = emptyMap(),
    /** Positions holding more than one row or any protected legacy slot. */
    val occurrenceCollisionPositions: Set<OccurrencePosition> = emptySet(),
    /** Immutable content for each locally known lyric version UUID. */
    val lyricVersions: Map<String, LocalLyricVersionContent> = emptyMap(),
    /** Local vocabulary, scope and study preferences used by v3 preview/restore. */
    val vocabulary: LocalVocabularySnapshot = LocalVocabularySnapshot(),
)

/**
 * Everything the import screen shows before a write is allowed.
 *
 * [verifiedSections] and [verifiedAudioEntries] are carried from
 * [MigrationPackageVerification.Verified] so the screen can state exactly what
 * was checked; a preview built from an unverified package is impossible because
 * [MigrationImportReader] only accepts the Verified value.
 */
data class MigrationImportPreview(
    val exportedAt: Long,
    val appVersionName: String,
    val appVersionCode: Long,
    val schemaVersion: Int,
    val mediaPolicy: MigrationMediaPolicy,
    val summary: MigrationDataSummary,
    val conflicts: List<MigrationImportConflict>,
    val audio: List<MigrationAudioImportItem>,
    val verifiedSections: List<VerifiedSection>,
    val verifiedAudioEntries: List<VerifiedAudioEntry>,
    /** Lyric positions whose assignment differs, each with both choices. */
    val occurrenceAssignments: List<MigrationOccurrenceAssignment> = emptyList(),
    /** Ticket 28 portable pronunciation media summary and missing-media guidance. */
    val pronunciationMedia: MigrationPronunciationMediaPreview = MigrationPronunciationMediaPreview(),
) {
    val hasConflicts: Boolean get() = conflicts.isNotEmpty()
    val isBlocked: Boolean get() = conflicts.any { it.blocking }
    val relinkCount: Int get() = audio.count { it.state == MigrationAudioImportState.RELINK_REQUIRED }
    val packedAudioCount: Int get() = audio.count { it.state == MigrationAudioImportState.PACKED }

    fun countsLabel(): String =
        "歌曲 ${summary.tracks} 首 · 词条 ${summary.lexemes} 个 · " +
            "复习事件 ${summary.reviewEvents} 条 · 音频 ${summary.audioFiles} 个"
}

/** Result of reading a package; a rejection never reaches the write path. */
sealed interface MigrationImportRead {
    data class Ready(
        val preview: MigrationImportPreview,
        val snapshot: MigrationImportSnapshot,
        /** Active choices observed when this preview was built; null means no local state row. */
        val expectedActiveVersions: Map<String, String?> = emptyMap(),
        /** Local vocabulary observed when this preview was built (stale v3 guard). */
        val expectedVocabulary: LocalVocabularySnapshot = LocalVocabularySnapshot(),
    ) : MigrationImportRead

    data class Rejected(val reason: String) : MigrationImportRead
}

/** What one confirmed apply actually did, for the result banner and tests. */
data class MigrationImportResult(
    val mode: MigrationImportMode,
    val insertedTracks: Int,
    val keptTracks: Int,
    val insertedLexemes: Int,
    val keptLexemes: Int,
    val insertedOccurrences: Int,
    val insertedEvents: Int,
    val relinkTracks: Int,
    /** Conflicting lyric positions whose local link was kept (the default). */
    val keptLocalAssignments: Int = 0,
    /** Conflicting lyric positions whose backup link the learner explicitly chose. */
    val adoptedBackupAssignments: Int = 0,
    /** Managed relative paths actually referenced by restored pronunciation recordings. */
    val usedPronunciationMediaPaths: Set<String> = emptySet(),
) {
    val totalTracks: Int get() = insertedTracks + keptTracks
}
