package com.lyricautopsy.app.migration

import com.lyricautopsy.app.usercontent.JsonException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 03 — v4 portable identity contract: two distinct UUIDs may share the
 * same language, headword and reading, while duplicate identities, broken
 * references and competing default markers are rejected before any write.
 */
class MigrationV4IdentityContractTest {
    // -----------------------------------------------------------------
    // v4 round trip of identical-looking peers
    // -----------------------------------------------------------------

    @Test
    fun `v4 package round trips two same headword lexemes with separate identity fields`() =
        runBlocking {
            val lexemes = listOf(
                peerA(),
                peerB(),
            )
            val occurrences = listOf(
                occurrence(
                    lexemeUuid = PEER_A,
                    trackUuid = MigrationImportFixtures.JA_A,
                    lineKey = MigrationImportFixtures.JA_LINE,
                    lineText = "雨が残る",
                    surface = "残る",
                    manuallyAssigned = false,
                ),
                occurrence(
                    lexemeUuid = PEER_B,
                    trackUuid = MigrationImportFixtures.MIXED,
                    lineKey = "ja|残る|2",
                    lineText = "残る",
                    surface = "残る",
                    manuallyAssigned = true,
                ),
            )
            val review = MigrationReviewExportSnapshot(
                states = listOf(
                    ExportedReviewState(PEER_A, "KNOW", 10L, 20L, 2, 10L),
                    ExportedReviewState(PEER_B, "FUZZY", 11L, 21L, 1, 11L),
                ),
                events = listOf(
                    ExportedReviewEvent(
                        PEER_A, "event-a", "FUZZY", "KNOW", true, true, 10L, 900L, "v1",
                    ),
                    ExportedReviewEvent(
                        PEER_B, "event-b", "FORGET", "FUZZY", false, false, 11L, null, "v1",
                    ),
                ),
            )
            val assembly = ready(assembleV4(lexemes, occurrences, review))
            assertEquals(MIGRATION_PACKAGE_SCHEMA_VERSION, assembly.packageValue.manifest.schemaVersion)
            assertEquals(MigrationSections.ALL_V4, assembly.packageValue.sections.keys.toList())
            MigrationSections.OPTIONAL_V4.forEach { section ->
                assertEquals("[]", assembly.packageValue.sections.getValue(section))
            }
            assertEquals(2, assembly.packageValue.manifest.dataSummary.lexemes)
            assertEquals(2, assembly.packageValue.manifest.dataSummary.occurrences)
            assertEquals(2, assembly.packageValue.manifest.dataSummary.reviewStates)
            assertEquals(2, assembly.packageValue.manifest.dataSummary.reviewEvents)

            val verified = verified(assembly.packageText)
            val decoded = MigrationManifestCodec.decode(assembly.packageText)
                as MigrationPackageDecode.Valid
            assertEquals(lexemes, MigrationLexemeExport.decodeSnapshot(decoded.migrationPackage.sections).lexemes)
            assertEquals(
                occurrences,
                MigrationLexemeExport.decodeSnapshot(decoded.migrationPackage.sections).occurrences,
            )

            val ready = MigrationImportReader.read(verified, MigrationImportLibrarySnapshot())
                as? MigrationImportRead.Ready
                ?: throw AssertionError("v4 preview was rejected")
            assertFalse(ready.preview.isBlocked)
            assertTrue(ready.preview.conflicts.isEmpty())
            assertEquals(lexemes, ready.snapshot.lexemes)
            assertEquals(occurrences, ready.snapshot.occurrences)
            assertEquals(review.states, ready.snapshot.reviewStates)
            assertEquals(review.events, ready.snapshot.reviewEvents)
            assertEquals(2, ready.preview.summary.lexemes)
        }

    // -----------------------------------------------------------------
    // Identity, marker and reference rejection
    // -----------------------------------------------------------------

    @Test
    fun `v4 rejects marker zero in decode validation and export`() = runBlocking {
        val badJson = """
            [{"externalUuid":"$PEER_A","language":"ja","normalizedForm":"残る",
              "displayForm":"残る","partOfSpeech":null,"ipa":null,"reading":"のこる",
              "baseMeaning":null,"meaningSource":null,"createdAt":1,
              "learnerCreated":false,"recallCue":null,"recognitionDefault":0}]
        """.trimIndent()
        val thrown = assertThrows(JsonException::class.java) {
            MigrationLexemeExport.decodeLexemes(badJson)
        }
        assertTrue(thrown.message.orEmpty().contains("recognitionDefault"))

        val invalid = lexemesSnapshot(listOf(peerA().copy(recognitionDefault = 0)))
        assertTrue(
            MigrationLexemeExport.rejectionReason(invalid).orEmpty().contains("recognitionDefault"),
        )
        val rejected = assembleV4(listOf(peerA().copy(recognitionDefault = 0)))
            as MigrationPackageAssemblyResult.Rejected
        assertTrue(rejected.reason.contains("recognitionDefault"))
    }

    @Test
    fun `v4 rejects zero or multiple claimed defaults in one group`() = runBlocking {
        val zero = lexemesSnapshot(
            listOf(peerA().copy(recognitionDefault = null), peerB()),
        )
        assertTrue(
            MigrationLexemeExport.rejectionReason(zero).orEmpty()
                .contains("没有声明 recognitionDefault=1"),
        )
        val zeroResult = assembleV4(
            listOf(peerA().copy(recognitionDefault = null), peerB()),
        ) as MigrationPackageAssemblyResult.Rejected
        assertTrue(zeroResult.reason.contains("recognitionDefault"))

        val multiple = lexemesSnapshot(listOf(peerA(), peerB().copy(recognitionDefault = 1)))
        val multipleReason = MigrationLexemeExport.rejectionReason(multiple).orEmpty()
        assertTrue(multipleReason.contains("只能有一个"))
        assertTrue(multipleReason.contains("normalizedForm"))
        val multipleResult = assembleV4(
            listOf(peerA(), peerB().copy(recognitionDefault = 1)),
        ) as MigrationPackageAssemblyResult.Rejected
        assertTrue(multipleResult.reason.contains("recognitionDefault"))
    }

    @Test
    fun `v4 rejects duplicate portable identities and broken references before writes`() = runBlocking {
        val duplicate = peerB().copy(externalUuid = PEER_A, recognitionDefault = null)
        val duplicateReason = MigrationLexemeExport.rejectionReason(
            lexemesSnapshot(listOf(peerA(), duplicate)),
        ).orEmpty()
        assertTrue(duplicateReason.contains("externalUuid 重复"))
        assertTrue(duplicateReason.contains(PEER_A))

        val broken = occurrence(
            lexemeUuid = "missing-lexeme",
            trackUuid = MigrationImportFixtures.JA_A,
            lineKey = MigrationImportFixtures.JA_LINE,
            lineText = "雨が残る",
            surface = "残る",
        )
        val brokenResult = assembleV4(listOf(peerA()), listOf(broken))
        assertTrue(brokenResult is MigrationPackageAssemblyResult.Rejected)

        val base = ready(assembleV4(listOf(peerA(), peerB()))).packageValue
        val brokenSections = LinkedHashMap(base.sections).apply {
            put(
                MigrationSections.OCCURRENCES,
                MigrationLexemeExport.encodeOccurrences(listOf(broken)),
            )
        }
        val brokenVerified = verifyRebuilt(base, brokenSections)
        val brokenRead = MigrationImportReader.read(brokenVerified, MigrationImportLibrarySnapshot())
        assertTrue(brokenRead is MigrationImportRead.Rejected)
        assertTrue((brokenRead as MigrationImportRead.Rejected).reason.contains("missing-lexeme"))

        // Duplicate UUID rows stay visible as a blocking preview conflict.
        val duplicateSections = LinkedHashMap(base.sections).apply {
            put(
                MigrationSections.LEXEMES,
                MigrationLexemeExport.encodeLexemes(listOf(peerA(), duplicate)),
            )
        }
        val duplicateVerified = verifyRebuilt(base, duplicateSections)
        val duplicateReady = MigrationImportReader.read(
            duplicateVerified,
            MigrationImportLibrarySnapshot(),
        ) as MigrationImportRead.Ready
        val duplicateConflict = duplicateReady.preview.conflicts.single {
            it.kind == MigrationImportConflictKind.DUPLICATE_ID_IN_PACKAGE
        }
        assertTrue(duplicateConflict.blocking)
        assertTrue(duplicateReady.preview.isBlocked)
    }

    // -----------------------------------------------------------------
    // Legacy readers and omitted optional sections
    // -----------------------------------------------------------------

    @Test
    fun `legacy v1 to v3 readers normalize identity fields and v3 keeps vocabulary with or without dictionaries`() =
        runBlocking {
            val oldLexeme = """
                [{"externalUuid":"$PEER_A","language":"ja","normalizedForm":"残る",
                  "displayForm":"残る","partOfSpeech":null,"ipa":null,"reading":"のこる",
                  "baseMeaning":null,"meaningSource":null,"createdAt":1}]
            """.trimIndent()
            for (schema in listOf(
                MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION,
                MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION,
                MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION,
            )) {
                val lexeme = MigrationLexemeExport.decodeLexemes(oldLexeme, schema).single()
                assertFalse(lexeme.learnerCreated)
                assertNull(lexeme.recallCue)
                assertEquals(1, lexeme.recognitionDefault)
            }

            for (includeDictionaries in listOf(true, false)) {
                val assembly = ready(
                    assembleV4(
                        listOf(peerA()),
                        vocabulary = dictionarySource(),
                        includeDictionaries = includeDictionaries,
                    ),
                )
                val legacy = asLegacyV3(assembly)
                val verified = verified(legacy.packageText)
                assertEquals(
                    MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION,
                    verified.packageValue.manifest.schemaVersion,
                )
                val ready = MigrationImportReader.read(verified, MigrationImportLibrarySnapshot())
                    as? MigrationImportRead.Ready
                    ?: throw AssertionError("v3 package was rejected")
                assertFalse(ready.preview.isBlocked)
                assertEquals(1, ready.snapshot.lexemes.size)
                assertTrue(ready.snapshot.lexemes.all { !it.learnerCreated && it.recallCue == null })
                assertTrue(ready.snapshot.lexemes.all { it.recognitionDefault == 1 })
                assertEquals(2, ready.snapshot.vocabularySettings.size)
                assertEquals(
                    if (includeDictionaries) 1 else 0,
                    ready.snapshot.vocabularyEntries.size,
                )
                assertTrue(ready.snapshot.vocabularyEntries.all { it.language == "ja" })
            }
        }

    @Test
    fun `missing optional v4 sections are omitted-safe and non-empty reserved data is rejected`() =
        runBlocking {
            val base = ready(assembleV4(listOf(peerA(), peerB()))).packageValue
            val partialSections = LinkedHashMap(base.sections).apply {
                MigrationSections.OPTIONAL_V4.forEach { remove(it) }
            }
            val summary = MigrationDataSummary.fromSections(
                partialSections,
                MIGRATION_PACKAGE_SCHEMA_VERSION,
            ) ?: throw AssertionError("partial sections are not arrays")
            val partial = MigrationPackage(
                manifest = base.manifest.copy(
                    checksums = MigrationChecksums.compute(partialSections),
                    dataSummary = summary,
                ),
                sections = partialSections,
            )
            val text = (MigrationManifestCodec.encode(partial) as MigrationPackageEncode.Valid).text
            val verified = verified(text)
            val ready = MigrationImportReader.read(verified, MigrationImportLibrarySnapshot())
                as? MigrationImportRead.Ready
                ?: throw AssertionError("partial v4 package was rejected")
            assertEquals(2, ready.snapshot.lexemes.size)
            MigrationSections.OPTIONAL_V4.forEach { section ->
                assertEquals(0, ready.preview.summary.countFor(section))
            }

            val reserved = LinkedHashMap(base.sections).apply {
                put(MigrationSections.PRONUNCIATION_TARGETS, "[{\"future\":true}]")
            }
            val reservedVerified = verifyRebuilt(base, reserved)
            val rejected = MigrationImportReader.read(reservedVerified, MigrationImportLibrarySnapshot())
            assertTrue(rejected is MigrationImportRead.Rejected)
            assertTrue(
                (rejected as MigrationImportRead.Rejected).reason
                    .contains(MigrationSections.PRONUNCIATION_TARGETS),
            )
        }

    // -----------------------------------------------------------------
    // Competing defaults
    // -----------------------------------------------------------------

    @Test
    fun `competing defaults are reported without blocking and local choice wins on merge`() =
        runBlocking {
            val verified = verified(ready(assembleV4(listOf(peerA(), peerB()))).packageText)
            val local = MigrationImportLibrarySnapshot(
                lexemeUuids = setOf("local-peer"),
                lexemeHeadForms = setOf("ja" to "残る"),
                lexemeIdentities = mapOf(
                    "local-peer" to MigrationLexemeIdentity("ja", "残る"),
                ),
                recognitionDefaults = mapOf(("ja" to "残る") to "local-peer"),
            )
            val ready = MigrationImportReader.read(verified, local) as MigrationImportRead.Ready
            val conflict = ready.preview.conflicts.single {
                it.kind == MigrationImportConflictKind.RECOGNITION_DEFAULT_CONFLICT
            }
            assertFalse(conflict.blocking)
            assertEquals(PEER_A, conflict.identity)
            assertTrue(conflict.detail.contains("local-peer"))
            assertFalse(ready.preview.isBlocked)

            val sameDefault = local.copy(recognitionDefaults = mapOf(("ja" to "残る") to PEER_A))
            val sameReady = MigrationImportReader.read(verified, sameDefault) as MigrationImportRead.Ready
            assertTrue(
                sameReady.preview.conflicts.none {
                    it.kind == MigrationImportConflictKind.RECOGNITION_DEFAULT_CONFLICT
                },
            )

            // A legacy v3 package normalizes its unique entry to the claimed default.
            val legacy = asLegacyV3(ready(assembleV4(listOf(peerA()))))
            val legacyVerified = verified(legacy.packageText)
            val legacyReady = MigrationImportReader.read(legacyVerified, local)
                as MigrationImportRead.Ready
            val legacyConflict = legacyReady.preview.conflicts.single {
                it.kind == MigrationImportConflictKind.RECOGNITION_DEFAULT_CONFLICT
            }
            assertFalse(legacyConflict.blocking)
            assertTrue(legacyConflict.detail.contains("local-peer"))
        }

    @Test
    fun `v4 occurrence manual flag round trips and legacy defaults to false`() {
        val occurrence = occurrence(
            lexemeUuid = PEER_B,
            trackUuid = MigrationImportFixtures.MIXED,
            lineKey = "ja|残る|2",
            lineText = "残る",
            surface = "残る",
            manuallyAssigned = true,
        )
        val encoded = MigrationLexemeExport.encodeOccurrences(listOf(occurrence))
        assertEquals(occurrence, MigrationLexemeExport.decodeOccurrences(encoded).single())
        val legacy = MigrationLexemeExport.decodeOccurrences(encoded, 3).single()
        assertFalse(legacy.manuallyAssigned)

        val legacyJson = """
            [{"lexemeUuid":"$PEER_A","trackUuid":"${MigrationImportFixtures.JA_A}",
              "lineKey":"${MigrationImportFixtures.JA_LINE}","language":"ja","surface":"残る",
              "utf16Start":2,"utf16End":4,"contextualMeaning":null,"provenance":null,
              "createdAt":1,"versionUuid":"${MigrationImportFixtures.JA_A}"}]
        """.trimIndent()
        val decoded = MigrationLexemeExport.decodeOccurrences(legacyJson, 3).single()
        assertFalse(decoded.manuallyAssigned)
        assertNotNull(decoded.lexemeUuid)
    }

    // -----------------------------------------------------------------
    // Fixtures
    // -----------------------------------------------------------------

    private fun peerA() = ExportedLexeme(
        externalUuid = PEER_A,
        language = "ja",
        normalizedForm = "残る",
        displayForm = "残る",
        partOfSpeech = "verb",
        ipa = null,
        reading = "のこる",
        baseMeaning = "留下",
        meaningSource = "DICTIONARY",
        createdAt = 100L,
        learnerCreated = true,
        recallCue = "雨が残る",
        recognitionDefault = 1,
    )

    private fun peerB() = ExportedLexeme(
        externalUuid = PEER_B,
        language = "ja",
        normalizedForm = "残る",
        displayForm = "残る",
        partOfSpeech = "verb",
        ipa = null,
        reading = "のこる",
        baseMeaning = "残留",
        meaningSource = "DICTIONARY",
        createdAt = 200L,
        learnerCreated = false,
        recallCue = null,
        recognitionDefault = null,
    )

    private fun lexemesSnapshot(lexemes: List<ExportedLexeme>) = MigrationLexemeExportSnapshot(
        lexemes = lexemes,
        occurrences = emptyList(),
        languagePacks = emptyList(),
    )

    private fun occurrence(
        lexemeUuid: String,
        trackUuid: String,
        lineKey: String,
        lineText: String,
        surface: String,
        manuallyAssigned: Boolean = false,
    ): ExportedOccurrence {
        val start = lineText.indexOf(surface)
        return ExportedOccurrence(
            lexemeUuid = lexemeUuid,
            trackUuid = trackUuid,
            versionUuid = trackUuid,
            lineKey = lineKey,
            language = "ja",
            surface = surface,
            utf16Start = start,
            utf16End = start + surface.length,
            contextualMeaning = "上下文：$surface",
            provenance = "DICTIONARY",
            createdAt = 300L,
            manuallyAssigned = manuallyAssigned,
        )
    }

    private fun dictionarySource(): MigrationVocabularyExportSource =
        object : MigrationVocabularyExportSource {
            override suspend fun snapshot(includeDictionaries: Boolean) =
                MigrationVocabularyExportSnapshot(
                    settings = listOf(
                        ExportedVocabularySettings("en", "ALL", includeDictionaries),
                        ExportedVocabularySettings("ja", "ALL", includeDictionaries),
                    ),
                    entries = if (includeDictionaries) {
                        listOf(
                            ExportedVocabularyEntry(
                                language = "ja",
                                normalizedForm = "残る",
                                displayForm = "残る",
                                senses = listOf(
                                    ExportedVocabularySense("verb", "留下", null, "のこる"),
                                ),
                            ),
                        )
                    } else {
                        emptyList()
                    },
                )
        }

    private suspend fun assembleV4(
        lexemes: List<ExportedLexeme>,
        occurrences: List<ExportedOccurrence> = emptyList(),
        review: MigrationReviewExportSnapshot = MigrationReviewExportSnapshot(emptyList(), emptyList()),
        vocabulary: MigrationVocabularyExportSource = EmptyMigrationVocabularyExportSource,
        includeDictionaries: Boolean = true,
    ): MigrationPackageAssemblyResult {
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
        val lexemeSnapshot = MigrationLexemeExportSnapshot(
            lexemes = lexemes,
            occurrences = occurrences,
            languagePacks = MigrationImportFixtures.lexemes().languagePacks,
        )
        return MigrationPackageAssembler(
            tracks = object : MigrationTrackExportSource {
                override suspend fun snapshot() = MigrationImportFixtures.tracks()
            },
            lexemes = object : MigrationLexemeExportSource {
                override suspend fun snapshot() = lexemeSnapshot
            },
            userContent = object : MigrationUserContentExportSource {
                override suspend fun snapshot() = MigrationUserContentExportSnapshot(emptyList())
            },
            review = object : MigrationReviewExportSource {
                override suspend fun snapshot() = review
            },
            grammar = object : MigrationGrammarExportSource {
                override suspend fun snapshot() = MigrationGrammarExportSnapshot(emptyList())
            },
            audio = audio,
            appIdentity = MigrationAppIdentity("1.14.0-v4-test", 1_140L),
            now = { MigrationImportFixtures.EXPORTED_AT },
            vocabulary = vocabulary,
        ).assemble(MigrationMediaPolicy.METADATA_ONLY, includeDictionaries)
    }

    private fun ready(result: MigrationPackageAssemblyResult): MigrationPackageAssembly =
        (result as? MigrationPackageAssemblyResult.Ready
            ?: throw AssertionError("expected Ready, got $result")).assembly

    private fun verified(text: String): MigrationPackageVerification.Verified =
        MigrationPackageVerifier.verify(text) as? MigrationPackageVerification.Verified
            ?: throw AssertionError("package did not verify: $text")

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

    private fun verifyRebuilt(
        original: MigrationPackage,
        sections: Map<String, String>,
    ): MigrationPackageVerification.Verified {
        val summary = MigrationDataSummary.fromSections(
            sections,
            original.manifest.schemaVersion,
        ) ?: throw AssertionError("rebuilt sections are not arrays")
        val rebuilt = MigrationPackage(
            manifest = original.manifest.copy(
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary,
            ),
            sections = sections,
        )
        val text = (MigrationManifestCodec.encode(rebuilt) as MigrationPackageEncode.Valid).text
        return verified(text)
    }

    private companion object {
        const val PEER_A = "lexeme-ja-nokoru-a"
        const val PEER_B = "lexeme-ja-nokoru-b"
    }
}
