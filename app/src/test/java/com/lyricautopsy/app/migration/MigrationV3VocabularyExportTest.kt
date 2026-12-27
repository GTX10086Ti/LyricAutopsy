package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.MigrationLearningRecordRow
import com.lyricautopsy.app.data.MigrationPendingExtractionRow
import com.lyricautopsy.app.data.MigrationVocabularyEntryRow
import com.lyricautopsy.app.data.MigrationVocabularyExportDao
import com.lyricautopsy.app.data.MigrationVocabularyLanguageStateRow
import com.lyricautopsy.app.data.MigrationVocabularyRawSnapshot
import com.lyricautopsy.app.data.MigrationVocabularySenseRow
import com.lyricautopsy.app.data.VocabularyGroupEntity
import com.lyricautopsy.app.data.VocabularyMembershipEntity
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.study.ScopeMode
import com.lyricautopsy.app.study.StudyPreference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 21 — portable v3 vocabulary export and older-package readability.
 *
 * Pure Kotlin: the Room DAO is replaced by an in-memory fake, while the real
 * codec, assembler, verifier and import reader run unchanged.
 */
class MigrationV3VocabularyExportTest {
    // -----------------------------------------------------------------
    // Codec and canonical order
    // -----------------------------------------------------------------

    @Test
    fun `v3 sections round trip with ordered senses and canonical keys`() {
        val snapshot = sampleSnapshot()
        val sections = MigrationVocabularyExport.sectionsOf(snapshot)

        assertEquals(
            listOf(
                MigrationSections.VOCABULARY_SETTINGS,
                MigrationSections.VOCABULARY_GROUPS,
                MigrationSections.VOCABULARY_MEMBERSHIPS,
                MigrationSections.VOCABULARY_ENTRIES,
                MigrationSections.STUDY_PREFERENCES,
            ),
            sections.keys.toList(),
        )
        assertEquals(snapshot, MigrationVocabularyExport.decodeSnapshot(sections))
        assertTrue(
            sections.getValue(MigrationSections.VOCABULARY_ENTRIES)
                .contains("\"senses\":[{\"partOfSpeech\":\"verb\",\"meaning\":\"停留\","),
        )
        // No local-only bookkeeping leaks into the portable rows.
        listOf("dictionaryRevision", "searchKey", "senseOrder", "lexemeId", "fileUri", "pending")
            .forEach { forbidden ->
                assertFalse(
                    "v3 sections leaked $forbidden",
                    sections.values.any { it.contains(forbidden) },
                )
            }
    }

    @Test
    fun `v1 and v2 decode to neutral empty vocabulary defaults`() {
        assertEquals(
            MigrationVocabularyExportSnapshot(),
            MigrationVocabularyExport.decodeSnapshot(emptyMap(), MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION),
        )
        assertEquals(
            MigrationVocabularyExportSnapshot(),
            MigrationVocabularyExport.decodeSnapshot(emptyMap(), MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION),
        )
    }

    @Test
    fun `validation rejects duplicate keys unsupported modes and dangling references`() {
        val valid = sampleSnapshot()
        assertNull(MigrationVocabularyExport.rejectionReason(valid, validLexemeUuids()))

        fun reason(
            snapshot: MigrationVocabularyExportSnapshot = valid,
            lexemes: Set<String>? = validLexemeUuids(),
        ): String = MigrationVocabularyExport.rejectionReason(snapshot, lexemes)
            ?: throw AssertionError("expected rejection for $snapshot")

        assertTrue(
            reason(valid.copy(settings = valid.settings.drop(1))).contains("缺少语言"),
        )
        assertTrue(
            reason(
                valid.copy(
                    settings = valid.settings.map {
                        if (it.language == "en") it.copy(scopeMode = "SOME") else it
                    },
                ),
            ).contains("scopeMode"),
        )
        assertTrue(
            reason(valid.copy(settings = valid.settings + valid.settings.first()))
                .contains("重复"),
        )
        assertTrue(
            reason(valid.copy(groups = valid.groups + valid.groups.first())).contains("重复"),
        )
        assertTrue(
            reason(
                valid.copy(
                    memberships = valid.memberships + valid.memberships.first(),
                ),
            ).contains("重复"),
        )
        assertTrue(
            reason(
                valid.copy(
                    memberships = valid.memberships + ExportedVocabularyMembership(
                        "en", "missing-group", "happy",
                    ),
                ),
            ).contains("不存在的分组"),
        )
        assertTrue(
            reason(valid.copy(entries = valid.entries + valid.entries.first()))
                .contains("词典条目重复"),
        )
        assertTrue(
            reason(
                valid.copy(
                    settings = valid.settings.map {
                        if (it.language == "en") it.copy(dictionaryIncluded = false) else it
                    },
                ),
            ).contains("dictionaryIncluded=false"),
        )
        assertTrue(
            reason(
                valid.copy(
                    entries = listOf(
                        valid.entries.first().copy(
                            senses = listOf(ExportedVocabularySense(reading = "のこる")),
                        ),
                    ),
                ),
            ).contains("英语词条"),
        )
        assertTrue(
            reason(
                valid.copy(
                    entries = valid.entries.map {
                        if (it.language == "ja") {
                            it.copy(senses = listOf(ExportedVocabularySense(ipa = "/no/")))
                        } else {
                            it
                        }
                    },
                ),
            ).contains("日语词条"),
        )
        assertTrue(
            reason(
                valid.copy(
                    studyPreferences = valid.studyPreferences + valid.studyPreferences.first(),
                ),
            ).contains("重复"),
        )
        assertTrue(
            reason(
                valid.copy(
                    studyPreferences = valid.studyPreferences +
                        ExportedStudyPreference("missing-lexeme", StudyPreference.FOLLOW.storageKey),
                ),
            ).contains("不存在的词条"),
        )
        assertTrue(
            reason(
                valid.copy(
                    studyPreferences = listOf(
                        ExportedStudyPreference(
                            valid.studyPreferences.first().lexemeUuid,
                            "SOMETIMES",
                        ),
                    ),
                ),
            ).contains("学习偏好不支持"),
        )
    }

    // -----------------------------------------------------------------
    // Room export source behaviour (via an in-memory DAO fake)
    // -----------------------------------------------------------------

    @Test
    fun `export source writes canonical rows and effective preferences`() = runBlocking {
        val source = RoomMigrationVocabularyExportSource(FakeVocabularyDao(rawSnapshot()))
        val snapshot = source.snapshot(includeDictionaries = true)

        assertEquals(
            listOf(
                ExportedVocabularySettings("en", ScopeMode.SELECTED.storageKey, true),
                ExportedVocabularySettings("ja", ScopeMode.ALL.storageKey, true),
            ),
            snapshot.settings,
        )
        assertEquals(
            listOf(
                ExportedVocabularyGroup("en", "cet4", "CET-4", false),
                ExportedVocabularyGroup("en", "ielts", "IELTS", true),
                ExportedVocabularyGroup("ja", "n5", "N5", true),
            ),
            snapshot.groups,
        )
        assertEquals(
            listOf(
                ExportedVocabularyMembership("en", "cet4", "happy"),
                ExportedVocabularyMembership("en", "ielts", "happy"),
                ExportedVocabularyMembership("en", "ielts", "linger"),
                ExportedVocabularyMembership("ja", "n5", "残る"),
            ),
            snapshot.memberships,
        )
        // Entries are ordered by K and senses follow senseOrder, not row order.
        assertEquals(
            listOf("en/happy", "en/linger", "ja/残る"),
            snapshot.entries.map { "${it.language}/${it.normalizedForm}" },
        )
        val linger = snapshot.entries.single { it.normalizedForm == "linger" }
        assertEquals(
            listOf(
                ExportedVocabularySense("verb", "停留", "/ˈlɪŋɡər/", null),
                ExportedVocabularySense("noun", "逗留", null, null),
            ),
            linger.senses,
        )
        val happy = snapshot.entries.single { it.normalizedForm == "happy" }
        assertTrue(happy.senses.isEmpty())
        val nokoru = snapshot.entries.single { it.normalizedForm == "残る" }
        assertEquals(
            listOf(ExportedVocabularySense("verb", "留下", null, "のこる")),
            nokoru.senses,
        )
        // Effective FOLLOW is exported alongside FORCE/IGNORE for every lexeme.
        assertEquals(
            listOf(
                ExportedStudyPreference("lex-a", StudyPreference.FOLLOW.storageKey),
                ExportedStudyPreference("lex-b", StudyPreference.IGNORE.storageKey),
                ExportedStudyPreference("lex-c", StudyPreference.FORCE.storageKey),
            ),
            snapshot.studyPreferences,
        )
        assertNull(MigrationVocabularyExport.rejectionReason(snapshot))
    }

    @Test
    fun `omitting dictionaries keeps personal data and flags every language`() = runBlocking {
        val source = RoomMigrationVocabularyExportSource(FakeVocabularyDao(rawSnapshot()))
        val snapshot = source.snapshot(includeDictionaries = false)

        assertTrue(snapshot.entries.isEmpty())
        assertTrue(snapshot.settings.all { !it.dictionaryIncluded })
        assertEquals(2, snapshot.settings.size)
        assertEquals(3, snapshot.groups.size)
        assertEquals(4, snapshot.memberships.size)
        assertEquals(3, snapshot.studyPreferences.size)
        assertNull(MigrationVocabularyExport.rejectionReason(snapshot))
    }

    @Test
    fun `export source reports incomplete initial passes and invalid stored state`() = runBlocking {
        val pending = RoomMigrationVocabularyExportSource(
            FakeVocabularyDao(
                rawSnapshot().copy(
                    pendingExtractions = listOf(
                        MigrationPendingExtractionRow("version-a", "en"),
                    ),
                ),
            ),
        )
        val pendingFailure = runCatching { pending.snapshot(true) }.exceptionOrNull()
        assertTrue(pendingFailure is MigrationVocabularyExportRejection)
        assertTrue(pendingFailure!!.message.orEmpty().contains("首次词条识别尚未完成"))
        assertTrue(pendingFailure.message.orEmpty().contains("version-a"))

        val badScope = RoomMigrationVocabularyExportSource(
            FakeVocabularyDao(
                rawSnapshot().copy(
                    languageStates = listOf(MigrationVocabularyLanguageStateRow("en", "BROKEN")),
                ),
            ),
        )
        val scopeFailure = runCatching { badScope.snapshot(true) }.exceptionOrNull()
        assertTrue(scopeFailure is MigrationVocabularyExportRejection)
        assertTrue(scopeFailure!!.message.orEmpty().contains("scopeMode") ||
            scopeFailure.message.orEmpty().contains("学习范围模式无效"))

        val badPreference = RoomMigrationVocabularyExportSource(
            FakeVocabularyDao(
                rawSnapshot().copy(
                    learningRecords = listOf(MigrationLearningRecordRow("lex-a", "SOMETIMES")),
                ),
            ),
        )
        val preferenceFailure = runCatching { badPreference.snapshot(true) }.exceptionOrNull()
        assertTrue(preferenceFailure is MigrationVocabularyExportRejection)
        assertTrue(preferenceFailure!!.message.orEmpty().contains("学习偏好无效"))
    }

    // -----------------------------------------------------------------
    // Assembled v3 package and package reader
    // -----------------------------------------------------------------

    @Test
    fun `assembled v3 package carries ordered sections counts checksums and portable rows`() =
        runBlocking {
            val assembly = assembleV3()
            val packageValue = assembly.packageValue

            assertEquals(MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION, packageValue.manifest.schemaVersion)
            assertEquals(MigrationSections.ALL_V3, packageValue.sections.keys.toList())
            assertEquals(MigrationSections.ALL_V3.toSet(), packageValue.manifest.checksums.keys)
            assertEquals(2, packageValue.manifest.dataSummary.vocabularySettings)
            assertEquals(3, packageValue.manifest.dataSummary.vocabularyGroups)
            assertEquals(4, packageValue.manifest.dataSummary.vocabularyMemberships)
            assertEquals(3, packageValue.manifest.dataSummary.vocabularyEntries)
            assertEquals(2, packageValue.manifest.dataSummary.studyPreferences)
            assertEquals(2, packageValue.manifest.dataSummary.lexemes)
            assertEquals(1, packageValue.manifest.dataSummary.userContent)
            assertTrue(
                MigrationChecksums.verify(
                    packageValue.sections,
                    packageValue.manifest.checksums,
                ).isEmpty(),
            )

            val verification = MigrationPackageVerifier.verify(assembly.packageText)
            val verified = verification as? MigrationPackageVerification.Verified
                ?: throw AssertionError("v3 package did not verify: $verification")
            assertEquals(MigrationSections.ALL_V3, verified.sections.map { it.name })
            verified.sections.forEach { section ->
                assertEquals(
                    packageValue.manifest.checksums.getValue(section.name),
                    section.sha256,
                )
                assertEquals(
                    packageValue.manifest.dataSummary.countFor(section.name),
                    section.entryCount,
                )
            }
            listOf("lexemeId", "dictionaryRevision", "searchKey", "pendingExtractions", "fileUri")
                .forEach { forbidden ->
                    assertFalse(
                        "assembled v3 package leaked $forbidden",
                        assembly.packageText.contains("\"$forbidden\""),
                    )
                }
        }

    @Test
    fun `omitting dictionaries produces a valid v3 package with no entry rows`() = runBlocking {
        val assembly = assembleV3(includeDictionaries = false)
        val packageValue = assembly.packageValue

        assertEquals(0, packageValue.manifest.dataSummary.vocabularyEntries)
        assertEquals("[]", packageValue.sections.getValue(MigrationSections.VOCABULARY_ENTRIES))
        val settings = MigrationVocabularyExport.decodeSettings(
            packageValue.sections.getValue(MigrationSections.VOCABULARY_SETTINGS),
        )
        assertEquals(2, settings.size)
        assertTrue(settings.all { !it.dictionaryIncluded })
        // Personal vocabulary data remains in the same package.
        assertEquals(3, packageValue.manifest.dataSummary.vocabularyGroups)
        assertEquals(4, packageValue.manifest.dataSummary.vocabularyMemberships)
        assertEquals(2, packageValue.manifest.dataSummary.studyPreferences)
        assertTrue(
            MigrationPackageVerifier.verify(assembly.packageText) is
                MigrationPackageVerification.Verified,
        )
    }

    @Test
    fun `reader decodes a valid v3 package for restore without blocking`() =
        runBlocking {
            val assembly = assembleV3()
            val verified = MigrationPackageVerifier.verify(assembly.packageText)
                as MigrationPackageVerification.Verified
            val read = MigrationImportReader.read(verified, MigrationImportLibrarySnapshot())
            val ready = read as? MigrationImportRead.Ready
                ?: throw AssertionError("valid v3 preview was rejected: $read")

            assertEquals(3, ready.preview.schemaVersion)
            assertEquals(sampleSnapshot(), MigrationVocabularyExportSnapshot(
                settings = ready.snapshot.vocabularySettings,
                groups = ready.snapshot.vocabularyGroups,
                memberships = ready.snapshot.vocabularyMemberships,
                entries = ready.snapshot.vocabularyEntries,
                studyPreferences = ready.snapshot.studyPreferences,
            ))
            assertFalse(ready.preview.isBlocked)
            assertTrue(
                ready.preview.conflicts.none {
                    it.kind == MigrationImportConflictKind.RESTORE_VERSION_NOT_SUPPORTED
                },
            )
            assertEquals(LocalVocabularySnapshot(), ready.expectedVocabulary)
        }

    @Test
    fun `corrupt incomplete and unsupported v3 packages fail clearly`() = runBlocking {
        val valid = assembleV3()
        val verified = MigrationPackageVerifier.verify(valid.packageText)
            as MigrationPackageVerification.Verified

        val tampered = valid.packageText.replace("IELTS", "TAMPERED")
        val tamperedReason = (MigrationPackageVerifier.verify(tampered)
            as MigrationPackageVerification.Rejected).reason
        assertTrue(tamperedReason.contains(MigrationSections.VOCABULARY_GROUPS))
        assertTrue(tamperedReason.contains("校验和"))

        val unsupported = MigrationPackageVerifier.verify(
            valid.packageText.replaceFirst(Regex("\"schemaVersion\":\\d+"), "\"schemaVersion\":5"),
        ) as MigrationPackageVerification.Rejected
        assertTrue(unsupported.reason.contains("schemaVersion"))

        // Incomplete: the manifest is internally consistent for the remaining
        // sections, but a required v3 section is absent.
        val sections = LinkedHashMap(verified.packageValue.sections).apply {
            remove(MigrationSections.STUDY_PREFERENCES)
        }
        val incomplete = rebuildV3(verified.packageValue, sections)
        val incompleteReason = (MigrationImportReader.read(incomplete, MigrationImportLibrarySnapshot())
            as MigrationImportRead.Rejected).reason
        assertTrue(incompleteReason.contains(MigrationSections.STUDY_PREFERENCES))

        // Count mismatch is refused by the manifest contract before decoding.
        val wrongCount = MigrationPackageVerifier.verify(
            valid.packageText.replaceFirst("\"vocabularyGroups\":3", "\"vocabularyGroups\":9"),
        ) as MigrationPackageVerification.Rejected
        assertTrue(wrongCount.reason.contains("摘要计数"))

        // Missing language settings is rejected by the v3 codec.
        val emptySettings = rebuildV3(
            verified.packageValue,
            LinkedHashMap(verified.packageValue.sections).apply {
                put(MigrationSections.VOCABULARY_SETTINGS, "[]")
            },
        )
        val settingsReason = (MigrationImportReader.read(emptySettings, MigrationImportLibrarySnapshot())
            as MigrationImportRead.Rejected).reason
        assertTrue(settingsReason.contains("缺少语言"))

        // Dangling group reference is rejected through the package reader.
        val danglingSections = LinkedHashMap(verified.packageValue.sections).apply {
            put(
                MigrationSections.VOCABULARY_MEMBERSHIPS,
                MigrationVocabularyExport.encodeMemberships(
                    listOf(ExportedVocabularyMembership("en", "ghost-group", "happy")),
                ),
            )
        }
        val dangling = rebuildV3(verified.packageValue, danglingSections)
        val danglingReason = (MigrationImportReader.read(dangling, MigrationImportLibrarySnapshot())
            as MigrationImportRead.Rejected).reason
        assertTrue(danglingReason.contains("不存在的分组"))
        assertTrue(danglingReason.contains("ghost-group"))
    }

    @Test
    fun `v2 fixtures with versioned lyrics and clips remain readable after the bump`() = runBlocking {
        val base = MigrationImportFixtures.verified()
        val clip = ExportedPracticeClip(
            externalUuid = "clip-v2-live",
            trackUuid = MigrationImportFixtures.EN_A,
            sourceVersionUuid = MigrationImportFixtures.EN_A,
            lineKey = MigrationImportFixtures.EN_LINE,
            lineOrder = 1,
            contextText = "Every memory seems to linger",
            utf16Start = 0,
            utf16End = 7,
            selectedText = "Every",
            name = "v2 clip",
            source = "外部标注",
            estimated = true,
            startMs = 1_000L,
            endMs = 2_000L,
            createdAt = MigrationImportFixtures.CREATED_AT,
            status = MigrationPracticeClipExport.STATUS_ATTACHED,
            liveLineVersionUuid = MigrationImportFixtures.EN_A,
            liveLexemeUuid = MigrationImportFixtures.EN_LEXEME,
            liveOccurrenceStart = 22,
        )
        val sections = LinkedHashMap(base.packageValue.sections).apply {
            put(
                MigrationSections.PRACTICE_CLIPS,
                MigrationPracticeClipExport.encodePracticeClips(listOf(clip)),
            )
        }
        val summary = MigrationDataSummary.fromSections(
            sections,
            MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION,
        )!!
        val rebuilt = MigrationPackage(
            manifest = base.packageValue.manifest.copy(
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary,
            ),
            sections = sections,
        )
        val text = (MigrationManifestCodec.encode(rebuilt) as MigrationPackageEncode.Valid).text
        val verified = MigrationPackageVerifier.verify(text) as MigrationPackageVerification.Verified
        val ready = MigrationImportReader.read(verified, MigrationImportLibrarySnapshot())
            as? MigrationImportRead.Ready
            ?: throw AssertionError("v2 package was rejected after the version bump")

        assertEquals(MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION, ready.preview.schemaVersion)
        assertFalse(ready.preview.isBlocked)
        assertEquals(4, ready.snapshot.lyricVersions.size)
        assertEquals(listOf(clip), ready.snapshot.practiceClips)
        assertTrue(ready.snapshot.vocabularySettings.isEmpty())
        assertTrue(ready.snapshot.vocabularyEntries.isEmpty())
        assertTrue(ready.snapshot.studyPreferences.isEmpty())
    }

    @Test
    fun `v3 preview blocks incompatible lexeme uuid and headword identities`() = runBlocking {
        val verified = MigrationPackageVerifier.verify(assembleV3().packageText)
            as MigrationPackageVerification.Verified
        val uuidConflict = MigrationImportLibrarySnapshot(
            lexemeUuids = setOf(MigrationImportFixtures.EN_LEXEME),
            lexemeIdentities = mapOf(
                MigrationImportFixtures.EN_LEXEME to MigrationLexemeIdentity("ja", "のこる"),
            ),
        )
        val uuidReady = MigrationImportReader.read(verified, uuidConflict) as MigrationImportRead.Ready
        assertTrue(
            uuidReady.preview.conflicts.any {
                it.kind == MigrationImportConflictKind.LEXEME_IDENTITY_CONFLICT && it.blocking
            },
        )
        assertTrue(uuidReady.preview.isBlocked)

        val headConflict = MigrationImportLibrarySnapshot(
            lexemeUuids = setOf("other-local-lexeme"),
            lexemeHeadForms = setOf("en" to "linger"),
            lexemeIdentities = mapOf(
                "other-local-lexeme" to MigrationLexemeIdentity("en", "linger"),
            ),
            recognitionDefaults = mapOf(("en" to "linger") to "other-local-lexeme"),
        )
        val headReady = MigrationImportReader.read(verified, headConflict) as MigrationImportRead.Ready
        val defaultConflict = headReady.preview.conflicts.single {
            it.kind == MigrationImportConflictKind.RECOGNITION_DEFAULT_CONFLICT
        }
        assertFalse(defaultConflict.blocking)
        assertTrue(defaultConflict.detail.contains("other-local-lexeme"))
        assertFalse(headReady.preview.isBlocked)
    }

    @Test
    fun `v3 reader rejects orphan preferences inclusion mismatches and incompatible corrections`() =
        runBlocking {
            val verified = MigrationPackageVerifier.verify(assembleV3().packageText)
                as MigrationPackageVerification.Verified
            val base = verified.packageValue
            fun readWith(section: String, text: String): MigrationImportRead {
                val sections = LinkedHashMap(base.sections).apply { put(section, text) }
                return MigrationImportReader.read(rebuildV3(base, sections), MigrationImportLibrarySnapshot())
            }

            val orphan = readWith(
                MigrationSections.STUDY_PREFERENCES,
                MigrationVocabularyExport.encodeStudyPreferences(
                    listOf(
                        ExportedStudyPreference(
                            "ghost-lexeme",
                            StudyPreference.FORCE.storageKey,
                        ),
                    ),
                ),
            )
            assertTrue(orphan is MigrationImportRead.Rejected)
            assertTrue(
                (orphan as MigrationImportRead.Rejected).reason.contains("不存在的词条"),
            )

            val originalSettings = MigrationVocabularyExport.decodeSettings(
                base.sections.getValue(MigrationSections.VOCABULARY_SETTINGS),
            )
            val mismatch = readWith(
                MigrationSections.VOCABULARY_SETTINGS,
                MigrationVocabularyExport.encodeSettings(
                    originalSettings.map {
                        if (it.language == "en") it.copy(dictionaryIncluded = false) else it
                    },
                ),
            )
            assertTrue(mismatch is MigrationImportRead.Rejected)
            assertTrue(
                (mismatch as MigrationImportRead.Rejected).reason.contains("dictionaryIncluded=false"),
            )

            val badCorrection = readWith(
                MigrationSections.USER_CONTENT,
                MigrationUserContentExport.encodeUserContent(
                    listOf(
                        ExportedUserContent(
                            externalUuid = MigrationImportFixtures.JA_LEXEME,
                            note = null,
                            familiarity = "UNKNOWN",
                            hidden = false,
                            tags = emptyList(),
                            overrides = listOf(
                                ExportedUserOverride("IPA", "/no/", 2L),
                            ),
                            updatedAt = null,
                        ),
                    ),
                ),
            )
            assertTrue(badCorrection is MigrationImportRead.Rejected)
            assertTrue(
                (badCorrection as MigrationImportRead.Rejected).reason.contains("不适用于语言 ja"),
            )
        }

    // -----------------------------------------------------------------
    // Fixtures
    // -----------------------------------------------------------------

    private fun sampleSnapshot() = MigrationVocabularyExportSnapshot(
        settings = listOf(
            ExportedVocabularySettings("en", ScopeMode.SELECTED.storageKey, true),
            ExportedVocabularySettings("ja", ScopeMode.ALL.storageKey, true),
        ),
        groups = listOf(
            ExportedVocabularyGroup("en", "cet4", "CET-4", false),
            ExportedVocabularyGroup("en", "ielts", "IELTS", true),
            ExportedVocabularyGroup("ja", "n5", "N5", true),
        ),
        memberships = listOf(
            ExportedVocabularyMembership("en", "cet4", "happy"),
            ExportedVocabularyMembership("en", "ielts", "happy"),
            ExportedVocabularyMembership("en", "ielts", "linger"),
            ExportedVocabularyMembership("ja", "n5", "残る"),
        ),
        entries = listOf(
            ExportedVocabularyEntry(
                language = "en",
                normalizedForm = "happy",
                displayForm = "happy",
                senses = emptyList(),
            ),
            ExportedVocabularyEntry(
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                senses = listOf(
                    ExportedVocabularySense("verb", "停留", "/ˈlɪŋɡər/", null),
                    ExportedVocabularySense("noun", "逗留", null, null),
                ),
            ),
            ExportedVocabularyEntry(
                language = "ja",
                normalizedForm = "残る",
                displayForm = "残る",
                senses = listOf(
                    ExportedVocabularySense("verb", "留下", null, "のこる"),
                ),
            ),
        ),
        studyPreferences = listOf(
            ExportedStudyPreference(
                MigrationImportFixtures.EN_LEXEME,
                StudyPreference.FOLLOW.storageKey,
            ),
            ExportedStudyPreference(
                MigrationImportFixtures.JA_LEXEME,
                StudyPreference.IGNORE.storageKey,
            ),
        ),
    )

    private fun validLexemeUuids(): Set<String> =
        setOf(MigrationImportFixtures.EN_LEXEME, MigrationImportFixtures.JA_LEXEME)

    private fun rawSnapshot() = MigrationVocabularyRawSnapshot(
        languageStates = listOf(
            MigrationVocabularyLanguageStateRow("en", ScopeMode.SELECTED.storageKey),
        ),
        groups = listOf(
            // Deliberately unsorted to prove canonical ordering.
            VocabularyGroupEntity("ja", "n5", "N5", true),
            VocabularyGroupEntity("en", "ielts", "IELTS", true),
            VocabularyGroupEntity("en", "cet4", "CET-4", false),
        ),
        memberships = listOf(
            VocabularyMembershipEntity("ja", "n5", "残る"),
            VocabularyMembershipEntity("en", "ielts", "linger"),
            VocabularyMembershipEntity("en", "ielts", "happy"),
            VocabularyMembershipEntity("en", "cet4", "happy"),
        ),
        entries = listOf(
            MigrationVocabularyEntryRow("ja", "残る", "残る"),
            MigrationVocabularyEntryRow("en", "linger", "linger"),
            MigrationVocabularyEntryRow("en", "happy", "happy"),
        ),
        senses = listOf(
            // senseOrder 1 precedes senseOrder 0 in the raw list on purpose.
            MigrationVocabularySenseRow("en", "linger", 1, "noun", "逗留", null, null),
            MigrationVocabularySenseRow("en", "linger", 0, "verb", "停留", "/ˈlɪŋɡər/", null),
            MigrationVocabularySenseRow("ja", "残る", 0, "verb", "留下", null, "のこる"),
        ),
        learningRecords = listOf(
            MigrationLearningRecordRow("lex-c", StudyPreference.FORCE.storageKey),
            MigrationLearningRecordRow("lex-a", null),
            MigrationLearningRecordRow("lex-b", StudyPreference.IGNORE.storageKey),
        ),
        pendingExtractions = emptyList(),
    )

    private class FakeVocabularyDao(
        private val raw: MigrationVocabularyRawSnapshot,
    ) : MigrationVocabularyExportDao {
        override suspend fun languageStates() = raw.languageStates
        override suspend fun groups() = raw.groups
        override suspend fun memberships() = raw.memberships
        override suspend fun entries() = raw.entries
        override suspend fun senses() = raw.senses
        override suspend fun learningRecords() = raw.learningRecords
        override suspend fun pendingExtractions() = raw.pendingExtractions
    }

    private suspend fun assembleV3(
        includeDictionaries: Boolean = true,
    ): MigrationPackageAssembly {
        val fixtureVocabulary = sampleSnapshot()
        val vocabularySource = object : MigrationVocabularyExportSource {
            override suspend fun snapshot(includeDictionaries: Boolean) =
                fixtureVocabulary.copy(
                    settings = fixtureVocabulary.settings.map {
                        it.copy(dictionaryIncluded = includeDictionaries)
                    },
                    entries = if (includeDictionaries) fixtureVocabulary.entries else emptyList(),
                )
        }
        val audio = MigrationAudioPackager(
            source = object : MigrationAudioExportSource {
                override suspend fun candidates() = emptyList<ExportedAudioCandidate>()
            },
            reader = object : MigrationAudioReader {
                override fun displayName(locator: String): String? = null
                override fun byteSize(locator: String): Long? = null
                override fun open(locator: String): java.io.InputStream? = null
            },
        )
        val result = MigrationPackageAssembler(
            tracks = object : MigrationTrackExportSource {
                override suspend fun snapshot() = MigrationImportFixtures.tracks()
            },
            lexemes = object : MigrationLexemeExportSource {
                override suspend fun snapshot() = MigrationImportFixtures.lexemes()
            },
            userContent = object : MigrationUserContentExportSource {
                override suspend fun snapshot() = MigrationImportFixtures.userContent()
            },
            review = object : MigrationReviewExportSource {
                override suspend fun snapshot() = MigrationImportFixtures.review()
            },
            grammar = object : MigrationGrammarExportSource {
                override suspend fun snapshot() = MigrationImportFixtures.grammar()
            },
            audio = audio,
            appIdentity = MigrationAppIdentity("1.13.0-test", 1_130L),
            now = { MigrationImportFixtures.EXPORTED_AT },
            vocabulary = vocabularySource,
        ).assemble(MigrationMediaPolicy.METADATA_ONLY, includeDictionaries)
        val assembly = (result as? MigrationPackageAssemblyResult.Ready
            ?: throw AssertionError("v3 fixture rejected: $result")).assembly
        return asLegacyV3(assembly)
    }

    private fun asLegacyV3(assembly: MigrationPackageAssembly): MigrationPackageAssembly {
        val sections = LinkedHashMap<String, String>()
        MigrationSections.ALL_V3.forEach { section ->
            sections[section] = assembly.packageValue.sections.getValue(section)
        }
        val summary = MigrationDataSummary.fromSections(
            sections,
            MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION,
        ) ?: throw AssertionError("v3 sections are not arrays")
        val packageValue = MigrationPackage(
            manifest = assembly.packageValue.manifest.copy(
                schemaVersion = MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION,
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary,
            ),
            sections = sections,
        )
        val text = (MigrationManifestCodec.encode(packageValue) as MigrationPackageEncode.Valid).text
        return MigrationPackageAssembly(text, packageValue, assembly.audio)
    }

    private fun rebuildV3(
        original: MigrationPackage,
        sections: Map<String, String>,
    ): MigrationPackageVerification.Verified {
        val summary = MigrationDataSummary.fromSections(
            sections,
            MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION,
        )
            ?: throw AssertionError("v3 sections are not arrays")
        val rebuilt = MigrationPackage(
            manifest = original.manifest.copy(
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary,
            ),
            sections = sections,
        )
        val text = (MigrationManifestCodec.encode(rebuilt) as MigrationPackageEncode.Valid).text
        return MigrationPackageVerifier.verify(text) as MigrationPackageVerification.Verified
    }
}
