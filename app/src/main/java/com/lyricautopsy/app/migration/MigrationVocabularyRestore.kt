package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.study.StudyPreference
import com.lyricautopsy.app.vocabulary.vocabularySearchKey

/**
 * One persisted language scope row. Absence of a language in
 * [LocalVocabularySnapshot.states] means "no state row yet" (scope ALL).
 */
data class LocalVocabularyStateSnapshot(
    val language: String,
    val scopeMode: String,
)

/** One locally stored dictionary head with its ordered sense tuples. */
data class LocalVocabularyEntrySnapshot(
    val language: String,
    val normalizedForm: String,
    val displayForm: String,
    val searchKey: String,
    val senses: List<ExportedVocabularySense>,
)

/**
 * Flat read-only snapshot of the local vocabulary layer, used both to build a
 * v3 preview and to reject a stale confirmation before any write.
 */
data class LocalVocabularySnapshot(
    val states: List<LocalVocabularyStateSnapshot> = emptyList(),
    val groups: List<ExportedVocabularyGroup> = emptyList(),
    val memberships: List<ExportedVocabularyMembership> = emptyList(),
    val entries: List<LocalVocabularyEntrySnapshot> = emptyList(),
    val preferences: List<ExportedStudyPreference> = emptyList(),
) {
    fun normalized(): LocalVocabularySnapshot = LocalVocabularySnapshot(
        states = states.sortedBy { it.language },
        groups = groups.sortedWith(compareBy({ it.language }, { it.groupKey })),
        memberships = memberships.sortedWith(
            compareBy({ it.language }, { it.groupKey }, { it.normalizedForm }),
        ),
        entries = entries.sortedWith(compareBy({ it.language }, { it.normalizedForm })),
        preferences = preferences.sortedBy { it.lexemeUuid },
    )
}

/** What one language's dictionary section does on restore. */
sealed interface VocabularyDictionaryRestoreAction {
    data object None : VocabularyDictionaryRestoreAction

    /** MERGE: insert only heads absent locally; existing local heads stay untouched. */
    data class AddEntries(val entries: List<ExportedVocabularyEntry>) :
        VocabularyDictionaryRestoreAction

    /** REPLACE (included dictionary only): replace the whole language dictionary. */
    data class ReplaceEntries(val entries: List<ExportedVocabularyEntry>) :
        VocabularyDictionaryRestoreAction
}

/** Exact writes planned for one language's scope, groups, members and dictionary. */
data class VocabularyLanguageRestorePlan(
    val language: String,
    /** Non-null when the language state row must be created/updated to this scope mode. */
    val scopeModeToSet: String?,
    /** True when local groups and memberships are replaced by the incoming snapshot. */
    val replaceGroupSnapshot: Boolean,
    val groupsToInsert: List<ExportedVocabularyGroup>,
    val membershipsToInsert: List<ExportedVocabularyMembership>,
    val dictionary: VocabularyDictionaryRestoreAction,
    val bumpDictionaryRevision: Boolean,
) {
    val hasChanges: Boolean
        get() = scopeModeToSet != null || replaceGroupSnapshot ||
            groupsToInsert.isNotEmpty() || membershipsToInsert.isNotEmpty() ||
            dictionary != VocabularyDictionaryRestoreAction.None || bumpDictionaryRevision
}

/** One represented preference write; FOLLOW means deleting the sparse row. */
data class StudyPreferenceRestoreAction(
    val lexemeUuid: String,
    val preference: String,
)

data class VocabularyRestorePlan(
    val languages: List<VocabularyLanguageRestorePlan> = emptyList(),
    val preferences: List<StudyPreferenceRestoreAction> = emptyList(),
) {
    val hasChanges: Boolean get() = languages.any { it.hasChanges } || preferences.isNotEmpty()
}

/**
 * Ticket 22 — pure v3 vocabulary restore policy.
 *
 * MERGE keeps local conflicts, unions memberships and fills missing records.
 * When the destination language already has any local vocabulary configuration
 * (state row, group, membership or dictionary), its scope mode and selected set
 * are preserved and newly inserted groups start unselected, so merging cannot
 * silently broaden a learner's choices. A clean language adopts the incoming
 * scope and selected flags.
 *
 * REPLACE adopts each represented language's group snapshot, scope mode and
 * represented study preferences (including an explicit return to FOLLOW) and
 * replaces only dictionaries flagged `dictionaryIncluded`. An omitted
 * dictionary and every v1/v2 package leave unrelated local vocabulary intact.
 */
object MigrationVocabularyRestore {
    fun vocabularySnapshotOf(snapshot: MigrationImportSnapshot): MigrationVocabularyExportSnapshot =
        MigrationVocabularyExportSnapshot(
            settings = snapshot.vocabularySettings,
            groups = snapshot.vocabularyGroups,
            memberships = snapshot.vocabularyMemberships,
            entries = snapshot.vocabularyEntries,
            studyPreferences = snapshot.studyPreferences,
        )

    /**
     * Revalidates the v3 vocabulary and correction rules inside the write
     * transaction, so a hand-built snapshot cannot bypass the preview gate.
     * Returns null for v1/v2 packages (their defaults never touch vocabulary).
     */
    fun validate(snapshot: MigrationImportSnapshot): String? {
        if (snapshot.packageValue.manifest.schemaVersion < MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION) {
            return null
        }
        MigrationVocabularyExport.rejectionReason(
            snapshot = vocabularySnapshotOf(snapshot),
            lexemeUuids = snapshot.lexemes.map { it.externalUuid }.toSet(),
            vocabularyRequired = true,
        )?.let { return it }
        val languageByLexeme = snapshot.lexemes.associate { it.externalUuid to it.language }
        for (entry in snapshot.userContent) {
            val language = languageByLexeme[entry.externalUuid]
                ?: return "用户内容引用了包内不存在的词条 ${entry.externalUuid}"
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
        return null
    }

    /**
     * The parts of the local vocabulary snapshot this package's restore can
     * depend on. Dictionaries flagged omitted and preferences not represented
     * in the package are excluded so unrelated local edits never look stale.
     */
    fun relevantLocalSnapshot(
        incoming: MigrationVocabularyExportSnapshot,
        local: LocalVocabularySnapshot,
    ): LocalVocabularySnapshot {
        val includedLanguages = incoming.settings
            .filter { it.dictionaryIncluded }
            .mapTo(HashSet()) { it.language }
        val preferenceUuids = incoming.studyPreferences
            .mapTo(HashSet()) { it.lexemeUuid }
        return local.copy(
            entries = local.entries.filter { it.language in includedLanguages },
            preferences = local.preferences.filter { it.lexemeUuid in preferenceUuids },
        )
    }

    fun plan(
        snapshot: MigrationImportSnapshot,
        localInput: LocalVocabularySnapshot,
        mode: MigrationImportMode,
    ): VocabularyRestorePlan {
        if (snapshot.packageValue.manifest.schemaVersion < MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION) {
            return VocabularyRestorePlan()
        }
        val incoming = vocabularySnapshotOf(snapshot)
        val local = localInput.normalized()
        val localStateByLanguage = local.states.associate { it.language to it.scopeMode }
        val localGroupsByLanguage = local.groups.groupBy { it.language }
        val localMembershipsByLanguage = local.memberships.groupBy { it.language }
        val localEntriesByLanguage = local.entries.groupBy { it.language }
        val localPreferencesByUuid = local.preferences.associate { it.lexemeUuid to it.preference }

        val languagePlans = incoming.settings.sortedBy { it.language }.map { setting ->
            val language = setting.language
            val localState = localStateByLanguage[language]
            val localGroups = localGroupsByLanguage[language].orEmpty()
            val localMemberships = localMembershipsByLanguage[language].orEmpty()
            val localEntries = localEntriesByLanguage[language].orEmpty()
            val localConfigured = localState != null || localGroups.isNotEmpty() ||
                localMemberships.isNotEmpty() || localEntries.isNotEmpty()
            val incomingGroups = incoming.groups
                .filter { it.language == language }
                .sortedBy { it.groupKey }
            val incomingMemberships = incoming.memberships
                .filter { it.language == language }
                .sortedWith(compareBy({ it.groupKey }, { it.normalizedForm }))
            val incomingEntries = incoming.entries
                .filter { it.language == language }
                .sortedBy { it.normalizedForm }

            val scopeModeToSet: String?
            val replaceGroupSnapshot: Boolean
            val groupsToInsert: List<ExportedVocabularyGroup>
            val membershipsToInsert: List<ExportedVocabularyMembership>
            when (mode) {
                MigrationImportMode.MERGE -> {
                    val adoptScope = !localConfigured
                    scopeModeToSet = if (adoptScope) setting.scopeMode else null
                    replaceGroupSnapshot = false
                    val existingGroupKeys = localGroups.mapTo(HashSet()) { it.groupKey }
                    groupsToInsert = incomingGroups
                        .filter { it.groupKey !in existingGroupKeys }
                        .map { group ->
                            group.copy(selected = if (adoptScope) group.selected else false)
                        }
                    val existingMembers = localMemberships.mapTo(HashSet()) {
                        it.groupKey to it.normalizedForm
                    }
                    membershipsToInsert = incomingMemberships.filter {
                        (it.groupKey to it.normalizedForm) !in existingMembers
                    }
                }
                MigrationImportMode.REPLACE -> {
                    scopeModeToSet = if (localState != setting.scopeMode) {
                        setting.scopeMode
                    } else {
                        null
                    }
                    val groupsDiffer = localGroups.sortedBy { it.groupKey } != incomingGroups
                    val membershipsDiffer =
                        localMemberships.sortedWith(
                            compareBy({ it.groupKey }, { it.normalizedForm }),
                        ) != incomingMemberships
                    replaceGroupSnapshot = groupsDiffer || membershipsDiffer
                    groupsToInsert = if (replaceGroupSnapshot) incomingGroups else emptyList()
                    membershipsToInsert = if (replaceGroupSnapshot) {
                        incomingMemberships
                    } else {
                        emptyList()
                    }
                }
            }

            val dictionary: VocabularyDictionaryRestoreAction = when {
                !setting.dictionaryIncluded -> VocabularyDictionaryRestoreAction.None
                mode == MigrationImportMode.MERGE -> {
                    val localKeys = localEntries.mapTo(HashSet()) { it.normalizedForm }
                    val missing = incomingEntries.filter { it.normalizedForm !in localKeys }
                    if (missing.isEmpty()) {
                        VocabularyDictionaryRestoreAction.None
                    } else {
                        VocabularyDictionaryRestoreAction.AddEntries(missing)
                    }
                }
                else -> {
                    val target = incomingEntries.map { it.toLocalSnapshot() }
                    if (target == localEntries) {
                        VocabularyDictionaryRestoreAction.None
                    } else {
                        VocabularyDictionaryRestoreAction.ReplaceEntries(incomingEntries)
                    }
                }
            }

            VocabularyLanguageRestorePlan(
                language = language,
                scopeModeToSet = scopeModeToSet,
                replaceGroupSnapshot = replaceGroupSnapshot,
                groupsToInsert = groupsToInsert,
                membershipsToInsert = membershipsToInsert,
                dictionary = dictionary,
                bumpDictionaryRevision = dictionary != VocabularyDictionaryRestoreAction.None,
            )
        }

        val preferenceActions = incoming.studyPreferences
            .sortedBy { it.lexemeUuid }
            .mapNotNull { preference ->
                val localPreference = localPreferencesByUuid[preference.lexemeUuid]
                    ?.takeIf { it != StudyPreference.FOLLOW.storageKey }
                    ?: StudyPreference.FOLLOW.storageKey
                when (mode) {
                    MigrationImportMode.MERGE -> {
                        // Local conflicts win; only a missing effective exception
                        // is filled from the package.
                        if (localPreference == StudyPreference.FOLLOW.storageKey &&
                            preference.preference != StudyPreference.FOLLOW.storageKey
                        ) {
                            StudyPreferenceRestoreAction(preference.lexemeUuid, preference.preference)
                        } else {
                            null
                        }
                    }
                    MigrationImportMode.REPLACE -> {
                        if (localPreference == preference.preference) {
                            null
                        } else {
                            StudyPreferenceRestoreAction(preference.lexemeUuid, preference.preference)
                        }
                    }
                }
            }

        return VocabularyRestorePlan(languagePlans, preferenceActions)
    }

    private fun ExportedVocabularyEntry.toLocalSnapshot(): LocalVocabularyEntrySnapshot =
        LocalVocabularyEntrySnapshot(
            language = language,
            normalizedForm = normalizedForm,
            displayForm = displayForm,
            searchKey = vocabularySearchKey(language, displayForm),
            senses = senses,
        )
}
