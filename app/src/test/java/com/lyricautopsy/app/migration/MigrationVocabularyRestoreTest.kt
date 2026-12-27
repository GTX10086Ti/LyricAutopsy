package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.study.ScopeMode
import com.lyricautopsy.app.study.StudyPreference
import com.lyricautopsy.app.vocabulary.vocabularySearchKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 22 — pure v3 restore plan: merge/replace semantics, scope broadening
 * safeguards, omitted dictionaries, legacy defaults and validation.
 */
class MigrationVocabularyRestoreTest {
    @Test
    fun `clean destination merge adopts incoming scope groups dictionary and preferences`() {
        val snapshot = v3Snapshot()
        val plan = MigrationVocabularyRestore.plan(
            snapshot,
            LocalVocabularySnapshot(),
            MigrationImportMode.MERGE,
        )

        val en = plan.languages.single { it.language == "en" }
        assertEquals(ScopeMode.SELECTED.storageKey, en.scopeModeToSet)
        assertFalse(en.replaceGroupSnapshot)
        assertEquals(
            listOf(
                ExportedVocabularyGroup("en", "cet4", "CET-4", false),
                ExportedVocabularyGroup("en", "ielts", "IELTS", true),
            ),
            en.groupsToInsert,
        )
        assertEquals(
            listOf(
                ExportedVocabularyMembership("en", "cet4", "happy"),
                ExportedVocabularyMembership("en", "ielts", "happy"),
                ExportedVocabularyMembership("en", "ielts", "linger"),
            ),
            en.membershipsToInsert,
        )
        assertEquals(
            VocabularyDictionaryRestoreAction.AddEntries(
                listOf(EN_HAPPY, EN_LINGER),
            ),
            en.dictionary,
        )
        assertTrue(en.bumpDictionaryRevision)

        val ja = plan.languages.single { it.language == "ja" }
        assertEquals(ScopeMode.ALL.storageKey, ja.scopeModeToSet)
        assertEquals(
            listOf(ExportedVocabularyGroup("ja", "n5", "N5", true)),
            ja.groupsToInsert,
        )
        assertEquals(
            listOf(ExportedVocabularyMembership("ja", "n5", "残る")),
            ja.membershipsToInsert,
        )
        assertEquals(VocabularyDictionaryRestoreAction.None, ja.dictionary)
        assertFalse(ja.bumpDictionaryRevision)

        assertEquals(
            listOf(
                StudyPreferenceRestoreAction(JA_LEXEME, StudyPreference.IGNORE.storageKey),
            ),
            plan.preferences,
        )
        assertTrue(plan.hasChanges)
    }

    @Test
    fun `merge preserves local conflicts scope and selection while unioning memberships`() {
        val local = LocalVocabularySnapshot(
            states = listOf(LocalVocabularyStateSnapshot("en", ScopeMode.SELECTED.storageKey)),
            groups = listOf(
                ExportedVocabularyGroup("en", "ielts", "我的 IELTS", true),
            ),
            memberships = listOf(
                ExportedVocabularyMembership("en", "ielts", "happy"),
            ),
            entries = listOf(
                LocalVocabularyEntrySnapshot(
                    language = "en",
                    normalizedForm = "linger",
                    displayForm = "linger",
                    searchKey = vocabularySearchKey("en", "linger"),
                    senses = listOf(ExportedVocabularySense("verb", "本地释义", null, null)),
                ),
            ),
            preferences = listOf(
                ExportedStudyPreference(EN_LEXEME, StudyPreference.FORCE.storageKey),
            ),
        )
        val incoming = v3Snapshot().withVocabulary(
            settings = listOf(
                ExportedVocabularySettings("en", ScopeMode.ALL.storageKey, true),
                ExportedVocabularySettings("ja", ScopeMode.ALL.storageKey, true),
            ),
            groups = listOf(
                ExportedVocabularyGroup("en", "ielts", "IELTS", false),
                ExportedVocabularyGroup("en", "cet4", "CET-4", true),
                ExportedVocabularyGroup("ja", "n5", "N5", true),
            ),
            studyPreferences = listOf(
                ExportedStudyPreference(EN_LEXEME, StudyPreference.FOLLOW.storageKey),
                ExportedStudyPreference(JA_LEXEME, StudyPreference.FORCE.storageKey),
            ),
        )
        val plan = MigrationVocabularyRestore.plan(incoming, local, MigrationImportMode.MERGE)

        val en = plan.languages.single { it.language == "en" }
        // Existing local scope and selection are kept; the new group cannot broaden.
        assertNull(en.scopeModeToSet)
        assertFalse(en.replaceGroupSnapshot)
        assertEquals(
            listOf(ExportedVocabularyGroup("en", "cet4", "CET-4", false)),
            en.groupsToInsert,
        )
        assertEquals(
            listOf(
                ExportedVocabularyMembership("en", "cet4", "happy"),
                ExportedVocabularyMembership("en", "ielts", "linger"),
            ),
            en.membershipsToInsert,
        )
        // Local conflicting dictionary head stays; only the missing head is added.
        assertEquals(
            VocabularyDictionaryRestoreAction.AddEntries(listOf(EN_HAPPY)),
            en.dictionary,
        )
        assertTrue(en.bumpDictionaryRevision)

        // Local FORCE wins over incoming FOLLOW; a missing effective FORCE is filled.
        assertEquals(
            listOf(StudyPreferenceRestoreAction(JA_LEXEME, StudyPreference.FORCE.storageKey)),
            plan.preferences,
        )
    }

    @Test
    fun `replace adopts represented groups scope preferences and only included dictionaries`() {
        val local = LocalVocabularySnapshot(
            states = listOf(
                LocalVocabularyStateSnapshot("en", ScopeMode.SELECTED.storageKey),
            ),
            groups = listOf(
                ExportedVocabularyGroup("en", "old", "旧分组", true),
                ExportedVocabularyGroup("ja", "n5", "N5", false),
            ),
            memberships = listOf(
                ExportedVocabularyMembership("en", "old", "oldword"),
                ExportedVocabularyMembership("ja", "n5", "夜"),
            ),
            entries = listOf(
                LocalVocabularyEntrySnapshot(
                    language = "en",
                    normalizedForm = "old",
                    displayForm = "old",
                    searchKey = "old",
                    senses = emptyList(),
                ),
                LocalVocabularyEntrySnapshot(
                    language = "en",
                    normalizedForm = "linger",
                    displayForm = "linger",
                    searchKey = "linger",
                    senses = listOf(ExportedVocabularySense("verb", "旧释义", null, null)),
                ),
                LocalVocabularyEntrySnapshot(
                    language = "ja",
                    normalizedForm = "残る",
                    displayForm = "残る",
                    searchKey = "のこる",
                    senses = listOf(ExportedVocabularySense("verb", "日语本地释义", null, "のこる")),
                ),
            ),
            preferences = listOf(
                ExportedStudyPreference(EN_LEXEME, StudyPreference.FORCE.storageKey),
                ExportedStudyPreference("lex-other", StudyPreference.FORCE.storageKey),
            ),
        )
        val incoming = v3Snapshot().withVocabulary(
            settings = listOf(
                ExportedVocabularySettings("en", ScopeMode.ALL.storageKey, true),
                ExportedVocabularySettings("ja", ScopeMode.SELECTED.storageKey, false),
            ),
            groups = listOf(
                ExportedVocabularyGroup("en", "ielts", "IELTS", true),
                ExportedVocabularyGroup("ja", "n5", "N5", true),
            ),
            memberships = listOf(
                ExportedVocabularyMembership("en", "ielts", "happy"),
                ExportedVocabularyMembership("ja", "n5", "残る"),
            ),
            entries = listOf(EN_LINGER, EN_HAPPY),
            studyPreferences = listOf(
                ExportedStudyPreference(EN_LEXEME, StudyPreference.FOLLOW.storageKey),
                ExportedStudyPreference(JA_LEXEME, StudyPreference.FORCE.storageKey),
            ),
        )
        val plan = MigrationVocabularyRestore.plan(incoming, local, MigrationImportMode.REPLACE)

        val en = plan.languages.single { it.language == "en" }
        assertEquals(ScopeMode.ALL.storageKey, en.scopeModeToSet)
        assertTrue(en.replaceGroupSnapshot)
        assertEquals(
            listOf(ExportedVocabularyGroup("en", "ielts", "IELTS", true)),
            en.groupsToInsert,
        )
        assertEquals(
            listOf(ExportedVocabularyMembership("en", "ielts", "happy")),
            en.membershipsToInsert,
        )
        assertEquals(
            VocabularyDictionaryRestoreAction.ReplaceEntries(listOf(EN_HAPPY, EN_LINGER)),
            en.dictionary,
        )
        assertTrue(en.bumpDictionaryRevision)

        val ja = plan.languages.single { it.language == "ja" }
        assertEquals(ScopeMode.SELECTED.storageKey, ja.scopeModeToSet)
        // Existing local groups differ from the incoming snapshot (selected flag),
        // so the group snapshot is adopted even though the dictionary is omitted.
        assertTrue(ja.replaceGroupSnapshot)
        assertEquals(VocabularyDictionaryRestoreAction.None, ja.dictionary)
        assertFalse(ja.bumpDictionaryRevision)

        // Explicit FOLLOW resets FORCE; represented FORCE is written; unrepresented
        // local preferences stay untouched.
        assertEquals(
            listOf(
                StudyPreferenceRestoreAction(EN_LEXEME, StudyPreference.FOLLOW.storageKey),
                StudyPreferenceRestoreAction(JA_LEXEME, StudyPreference.FORCE.storageKey),
            ),
            plan.preferences,
        )
        assertTrue(plan.hasChanges)
    }

    @Test
    fun `repeating merge and replace plans after apply is a no-op`() {
        val incoming = v3Snapshot()
        val clean = LocalVocabularySnapshot()
        val mergePlan = MigrationVocabularyRestore.plan(incoming, clean, MigrationImportMode.MERGE)
        assertTrue(mergePlan.hasChanges)

        val afterMerge = LocalVocabularySnapshot(
            states = listOf(
                LocalVocabularyStateSnapshot("en", ScopeMode.SELECTED.storageKey),
                LocalVocabularyStateSnapshot("ja", ScopeMode.ALL.storageKey),
            ),
            groups = incoming.vocabularyGroups,
            memberships = incoming.vocabularyMemberships,
            entries = incoming.vocabularyEntries.map {
                LocalVocabularyEntrySnapshot(
                    language = it.language,
                    normalizedForm = it.normalizedForm,
                    displayForm = it.displayForm,
                    searchKey = vocabularySearchKey(it.language, it.displayForm),
                    senses = it.senses,
                )
            },
            preferences = incoming.studyPreferences.filter {
                it.preference != StudyPreference.FOLLOW.storageKey
            },
        )
        assertFalse(
            MigrationVocabularyRestore.plan(incoming, afterMerge, MigrationImportMode.MERGE)
                .hasChanges,
        )

        val replacePlan = MigrationVocabularyRestore.plan(incoming, afterMerge, MigrationImportMode.REPLACE)
        assertFalse(replacePlan.hasChanges)
        // A second replace on a clean destination reaches the same fixed point.
        val afterReplace = LocalVocabularySnapshot(
            states = listOf(
                LocalVocabularyStateSnapshot("en", ScopeMode.SELECTED.storageKey),
                LocalVocabularyStateSnapshot("ja", ScopeMode.ALL.storageKey),
            ),
            groups = incoming.vocabularyGroups,
            memberships = incoming.vocabularyMemberships,
            entries = afterMerge.entries,
            preferences = incoming.studyPreferences.filter {
                it.preference != StudyPreference.FOLLOW.storageKey
            },
        )
        assertFalse(
            MigrationVocabularyRestore.plan(incoming, afterReplace, MigrationImportMode.REPLACE)
                .hasChanges,
        )
        assertEquals(mergePlan.languages.map { it.language }, replacePlan.languages.map { it.language })
    }

    @Test
    fun `older v1 and v2 packages never touch local vocabulary`() {
        val local = LocalVocabularySnapshot(
            states = listOf(LocalVocabularyStateSnapshot("en", ScopeMode.SELECTED.storageKey)),
            groups = listOf(ExportedVocabularyGroup("en", "ielts", "IELTS", true)),
            memberships = listOf(ExportedVocabularyMembership("en", "ielts", "happy")),
            entries = listOf(
                LocalVocabularyEntrySnapshot(
                    "en", "happy", "happy", "happy",
                    listOf(ExportedVocabularySense("adj", "快乐", null, null)),
                ),
            ),
            preferences = listOf(ExportedStudyPreference(EN_LEXEME, StudyPreference.FORCE.storageKey)),
        )
        for (schema in listOf(
            MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION,
            MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION,
        )) {
            val snapshot = v3Snapshot().copy(
                packageValue = v3Snapshot().packageValue.copy(
                    manifest = v3Snapshot().packageValue.manifest.copy(schemaVersion = schema),
                ),
            )
            for (mode in MigrationImportMode.entries) {
                val plan = MigrationVocabularyRestore.plan(snapshot, local, mode)
                assertFalse("$schema/$mode must not change vocabulary", plan.hasChanges)
                assertTrue(plan.languages.isEmpty())
                assertTrue(plan.preferences.isEmpty())
            }
        }
    }

    @Test
    fun `validation rejects orphan preferences dangling groups inclusion mismatch and incompatible corrections`() {
        val valid = v3Snapshot()
        assertNull(MigrationVocabularyRestore.validate(valid))

        val orphan = valid.copy(
            studyPreferences = valid.studyPreferences +
                ExportedStudyPreference("ghost-lexeme", StudyPreference.FORCE.storageKey),
        )
        assertTrue(
            MigrationVocabularyRestore.validate(orphan).orEmpty().contains("不存在的词条"),
        )

        val dangling = valid.copy(
            vocabularyMemberships = valid.vocabularyMemberships +
                ExportedVocabularyMembership("en", "ghost-group", "happy"),
        )
        assertTrue(
            MigrationVocabularyRestore.validate(dangling).orEmpty().contains("不存在的分组"),
        )

        val mismatch = valid.copy(
            vocabularySettings = valid.vocabularySettings.map {
                if (it.language == "en") it.copy(dictionaryIncluded = false) else it
            },
        )
        assertTrue(
            MigrationVocabularyRestore.validate(mismatch).orEmpty()
                .contains("dictionaryIncluded=false"),
        )

        val badOverride = valid.copy(
            userContent = listOf(
                ExportedUserContent(
                    externalUuid = JA_LEXEME,
                    note = null,
                    familiarity = "UNKNOWN",
                    hidden = false,
                    tags = emptyList(),
                    overrides = listOf(
                        ExportedUserOverride(UserOverrideField.IPA.storageKey, "/no/", 2L),
                    ),
                    updatedAt = null,
                ),
            ),
        )
        assertTrue(
            MigrationVocabularyRestore.validate(badOverride).orEmpty()
                .contains("不适用于语言 ja"),
        )

        val unknownField = valid.copy(
            userContent = listOf(
                ExportedUserContent(
                    externalUuid = EN_LEXEME,
                    note = null,
                    familiarity = "UNKNOWN",
                    hidden = false,
                    tags = emptyList(),
                    overrides = listOf(ExportedUserOverride("STRESS", "x", 2L)),
                    updatedAt = null,
                ),
            ),
        )
        assertTrue(
            MigrationVocabularyRestore.validate(unknownField).orEmpty().contains("无法识别"),
        )

        val validOverride = valid.copy(
            userContent = listOf(
                ExportedUserContent(
                    externalUuid = EN_LEXEME,
                    note = null,
                    familiarity = "UNKNOWN",
                    hidden = false,
                    tags = emptyList(),
                    overrides = listOf(
                        ExportedUserOverride(UserOverrideField.IPA.storageKey, "/ˈlɪŋɡə/", 2L),
                    ),
                    updatedAt = null,
                ),
            ),
        )
        assertNull(MigrationVocabularyRestore.validate(validOverride))
    }

    @Test
    fun `stale comparison ignores omitted dictionaries and unrepresented preferences`() {
        val incoming = MigrationVocabularyRestore.vocabularySnapshotOf(v3Snapshot())
        val expected = LocalVocabularySnapshot(
            entries = listOf(
                LocalVocabularyEntrySnapshot("ja", "夜", "夜", "や", emptyList()),
            ),
            preferences = listOf(ExportedStudyPreference("lex-unrelated", "FORCE")),
        )
        val live = expected.copy(
            entries = listOf(
                LocalVocabularyEntrySnapshot("ja", "空", "空", "そら", emptyList()),
            ),
            preferences = listOf(ExportedStudyPreference("lex-unrelated", "IGNORE")),
        )
        assertEquals(
            MigrationVocabularyRestore.relevantLocalSnapshot(incoming, expected).normalized(),
            MigrationVocabularyRestore.relevantLocalSnapshot(incoming, live).normalized(),
        )
        // Included dictionary edits and represented preference edits stay relevant.
        val changedIncluded = expected.copy(
            entries = listOf(
                LocalVocabularyEntrySnapshot("en", "happy", "happy", "happy", emptyList()),
            ),
        )
        assertTrue(
            MigrationVocabularyRestore.relevantLocalSnapshot(incoming, changedIncluded).normalized() !=
                MigrationVocabularyRestore.relevantLocalSnapshot(incoming, expected).normalized(),
        )
        val changedPreference = expected.copy(
            preferences = listOf(ExportedStudyPreference(EN_LEXEME, "IGNORE")),
        )
        assertTrue(
            MigrationVocabularyRestore.relevantLocalSnapshot(incoming, changedPreference).normalized() !=
                MigrationVocabularyRestore.relevantLocalSnapshot(incoming, expected).normalized(),
        )
    }

    private fun MigrationImportSnapshot.withVocabulary(
        settings: List<ExportedVocabularySettings> = vocabularySettings,
        groups: List<ExportedVocabularyGroup> = vocabularyGroups,
        memberships: List<ExportedVocabularyMembership> = vocabularyMemberships,
        entries: List<ExportedVocabularyEntry> = vocabularyEntries,
        studyPreferences: List<ExportedStudyPreference> = this.studyPreferences,
    ): MigrationImportSnapshot = copy(
        vocabularySettings = settings,
        vocabularyGroups = groups,
        vocabularyMemberships = memberships,
        vocabularyEntries = entries,
        studyPreferences = studyPreferences,
    )

    private fun v3Snapshot(): MigrationImportSnapshot = MigrationImportSnapshot(
        packageValue = MigrationPackage(
            manifest = MigrationManifest(
                exportedAt = 1L,
                appVersionName = "test",
                appVersionCode = 1L,
                checksums = emptyMap(),
                dataSummary = MigrationDataSummary(),
                mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
                schemaVersion = MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION,
            ),
            sections = emptyMap(),
        ),
        tracks = emptyList(),
        lyricLines = emptyList(),
        lexemes = listOf(
            ExportedLexeme(
                externalUuid = EN_LEXEME,
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                partOfSpeech = "verb",
                ipa = "/ˈlɪŋɡər/",
                reading = null,
                baseMeaning = "停留",
                meaningSource = "DICTIONARY",
                createdAt = 1L,
            ),
            ExportedLexeme(
                externalUuid = JA_LEXEME,
                language = "ja",
                normalizedForm = "残る",
                displayForm = "残る",
                partOfSpeech = "verb",
                ipa = null,
                reading = "のこる",
                baseMeaning = "留下",
                meaningSource = "DICTIONARY",
                createdAt = 2L,
            ),
        ),
        occurrences = emptyList(),
        languagePacks = emptyList(),
        reviewStates = emptyList(),
        reviewEvents = emptyList(),
        grammarPacks = emptyList(),
        userContent = emptyList(),
        audioFiles = emptyList(),
        vocabularySettings = listOf(
            ExportedVocabularySettings("en", ScopeMode.SELECTED.storageKey, true),
            ExportedVocabularySettings("ja", ScopeMode.ALL.storageKey, false),
        ),
        vocabularyGroups = listOf(
            ExportedVocabularyGroup("en", "cet4", "CET-4", false),
            ExportedVocabularyGroup("en", "ielts", "IELTS", true),
            ExportedVocabularyGroup("ja", "n5", "N5", true),
        ),
        vocabularyMemberships = listOf(
            ExportedVocabularyMembership("en", "cet4", "happy"),
            ExportedVocabularyMembership("en", "ielts", "happy"),
            ExportedVocabularyMembership("en", "ielts", "linger"),
            ExportedVocabularyMembership("ja", "n5", "残る"),
        ),
        vocabularyEntries = listOf(EN_HAPPY, EN_LINGER),
        studyPreferences = listOf(
            ExportedStudyPreference(EN_LEXEME, StudyPreference.FOLLOW.storageKey),
            ExportedStudyPreference(JA_LEXEME, StudyPreference.IGNORE.storageKey),
        ),
    )

    private companion object {
        const val EN_LEXEME = "lexeme-linger"
        const val JA_LEXEME = "lexeme-nokoru"
        val EN_LINGER = ExportedVocabularyEntry(
            language = "en",
            normalizedForm = "linger",
            displayForm = "linger",
            senses = listOf(
                ExportedVocabularySense("verb", "停留", "/ˈlɪŋɡər/", null),
                ExportedVocabularySense("noun", "逗留", null, null),
            ),
        )
        val EN_HAPPY = ExportedVocabularyEntry(
            language = "en",
            normalizedForm = "happy",
            displayForm = "happy",
            senses = emptyList(),
        )
    }
}
