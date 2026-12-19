package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonValue
import com.lyricautopsy.app.usercontent.MAX_JSON_CHARS
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 16 — v2 package contract: schema-specific validation, versioned
 * sections, practice clips, cross-section parent chains and the shared
 * 5 Mi-character size limit.
 */
class MigrationV2ContractTest {
    @Test
    fun `v2 assembly carries every canonical section and count`() = runBlocking {
        val verified = MigrationImportFixtures.verified()
        val packageValue = verified.packageValue

        assertEquals(MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION, packageValue.manifest.schemaVersion)
        assertEquals(MigrationSections.ALL_V2, verified.sections.map { it.name })
        assertEquals(MigrationSections.ALL_V2.toSet(), packageValue.manifest.checksums.keys)
        assertEquals(4, packageValue.manifest.dataSummary.lyricVersions)
        assertEquals(0, packageValue.manifest.dataSummary.unboundGrammarMarkers)
        assertEquals(0, packageValue.manifest.dataSummary.practiceClips)
        assertTrue(
            MigrationChecksums.verify(
                packageValue.sections,
                packageValue.manifest.checksums,
            ).isEmpty(),
        )

        val tamperedSections = LinkedHashMap(packageValue.sections).apply {
            put(
                MigrationSections.LYRIC_VERSIONS,
                getValue(MigrationSections.LYRIC_VERSIONS).replace("原有歌词", "被篡改"),
            )
        }
        val rejected = MigrationPackageVerifier.verify(
            MigrationPackage(
                manifest = packageValue.manifest.copy(
                    checksums = packageValue.manifest.checksums,
                ),
                sections = tamperedSections,
            ),
        ) as MigrationPackageVerification.Rejected
        assertTrue(rejected.reason.contains(MigrationSections.LYRIC_VERSIONS))
        assertTrue(rejected.reason.contains("校验和"))
    }

    @Test
    fun `v1 package keeps its original section list and normalizes to legacy versions`() = runBlocking {
        val track = """
            {"externalUuid":"legacy-a","title":"Legacy","artist":null,"durationMs":1000,
             "primaryLanguage":"en","isMixedLanguage":false,"sourceFingerprint":"fp-a",
             "createdAt":5,"mediaSources":[]}
        """.trimIndent()
        val line = """
            {"trackUuid":"legacy-a","lineKey":"en|Hi|1","language":"en","lineOrder":1,
             "rawText":"[00:01.00]Hi","rawStartTimeMs":1000,"rawEndTimeMs":null,
             "rawLineNumber":1,"normalizedText":"Hi","startTimeMs":1000,"endTimeMs":2000,
             "timingSource":"DERIVED","validityState":"VALID","inlineTimingMs":null}
        """.trimIndent()
        val lexeme = """
            {"externalUuid":"lex-a","language":"en","normalizedForm":"hi","displayForm":"hi",
             "partOfSpeech":null,"ipa":null,"reading":null,"baseMeaning":"嗨",
             "meaningSource":"DICTIONARY","createdAt":5}
        """.trimIndent()
        val occurrence = """
            {"lexemeUuid":"lex-a","trackUuid":"legacy-a","lineKey":"en|Hi|1","language":"en",
             "surface":"Hi","utf16Start":0,"utf16End":2,"contextualMeaning":null,
             "provenance":null,"createdAt":5}
        """.trimIndent()
        val pack = """
            {"trackExternalUuid":"legacy-a","schemaVersion":1,"source":"external-llm-request",
             "model":null,"promptVersion":null,"explanationLanguage":"zh",
             "lyricsFingerprint":"lyrics-a","trackFingerprint":"fp-a","primaryLanguage":"en",
             "batchIndex":1,"batchTotal":1,"packGeneratedAt":null,"importedAt":10,
             "stateAtExport":"READY","lines":[],"hiddenPointKeys":[]}
        """.trimIndent()
        val sections = linkedMapOf(
            MigrationSections.TRACKS to "[$track]",
            MigrationSections.LYRIC_LINES to "[$line]",
            MigrationSections.LEXEMES to "[$lexeme]",
            MigrationSections.OCCURRENCES to "[$occurrence]",
            MigrationSections.REVIEW_STATES to "[]",
            MigrationSections.REVIEW_EVENTS to "[]",
            MigrationSections.GRAMMAR_PACKS to "[$pack]",
            MigrationSections.AUDIO_FILES to "[]",
            MigrationSections.USER_CONTENT to "[]",
            MigrationSections.LANGUAGE_PACKS to "[]",
        )
        assertEquals(MigrationSections.ALL_V1, sections.keys.toList())
        val packageValue = MigrationPackage(
            manifest = MigrationManifest(
                exportedAt = 1_700_000_000_000L,
                appVersionName = "legacy-v1",
                appVersionCode = 100L,
                checksums = MigrationChecksums.compute(sections),
                dataSummary = MigrationDataSummary.fromSections(
                    sections,
                    MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION,
                )!!,
                mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
                schemaVersion = MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION,
            ),
            sections = sections,
        )
        val text = (MigrationManifestCodec.encode(packageValue) as MigrationPackageEncode.Valid).text
        val verified = MigrationPackageVerifier.verify(text) as MigrationPackageVerification.Verified
        assertEquals(MigrationSections.ALL_V1, verified.sections.map { it.name })

        val ready = MigrationImportReader.read(verified, MigrationImportLibrarySnapshot())
            as MigrationImportRead.Ready
        assertEquals(1, ready.preview.schemaVersion)
        val snapshot = ready.snapshot
        assertEquals(1, snapshot.lyricVersions.size)
        val version = snapshot.lyricVersions.single()
        assertEquals("legacy-a", version.trackUuid)
        assertEquals("legacy-a", version.versionUuid)
        assertEquals("原有歌词", version.displayName)
        assertEquals("LEGACY", version.splitRule)
        assertNull(version.sourceText)
        assertNull(version.fileName)
        assertNull(version.contentFingerprint)
        assertEquals("legacy-a", snapshot.tracks.single().activeVersionUuid)
        assertTrue(snapshot.tracks.single().showTranslations)
        assertEquals("legacy-a", snapshot.lyricLines.single().versionUuid)
        assertNull(snapshot.lyricLines.single().translationText)
        assertEquals("legacy-a", snapshot.occurrences.single().versionUuid)
        assertEquals("legacy-a", snapshot.grammarPacks.single().metadata.versionUuid)
        assertTrue(snapshot.practiceClips.isEmpty())
        assertTrue(snapshot.unboundGrammarMarkers.isEmpty())

        // A v2 manifest cannot smuggle the v1 section list.
        val v2Manifest = packageValue.manifest.copy(
            schemaVersion = MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION,
            dataSummary = MigrationDataSummary.fromSections(
                sections,
                MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION,
            )!!,
        )
        val v2Text = (MigrationManifestCodec.encode(
            packageValue.copy(manifest = v2Manifest),
        ) as MigrationPackageEncode.Valid).text
        val v2Verified = MigrationPackageVerifier.verify(v2Text)
            as MigrationPackageVerification.Verified
        val rejected = MigrationImportReader.read(v2Verified, MigrationImportLibrarySnapshot())
        assertTrue(rejected is MigrationImportRead.Rejected)
        assertTrue((rejected as MigrationImportRead.Rejected).reason.contains(MigrationSections.LYRIC_VERSIONS))
    }

    @Test
    fun `v2 rejects v1-shaped v2 sections instead of guessing missing fields`() = runBlocking {
        val verified = MigrationImportFixtures.verified()
        val oldLine = """
            {"trackUuid":"track-en-a","lineKey":"en|x|1","language":"en","lineOrder":1,
             "rawText":"x","rawStartTimeMs":0,"rawEndTimeMs":null,"rawLineNumber":1,
             "normalizedText":"x","startTimeMs":0,"endTimeMs":1000,
             "timingSource":"RAW","validityState":"VALID","inlineTimingMs":null}
        """.trimIndent()
        val sections = LinkedHashMap(verified.packageValue.sections).apply {
            put(MigrationSections.LYRIC_LINES, "[$oldLine]")
        }
        val summary = MigrationDataSummary.fromSections(sections)!!
        val rebuilt = MigrationPackage(
            manifest = verified.packageValue.manifest.copy(
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary,
            ),
            sections = sections,
        )
        val ready = MigrationImportReader.read(
            MigrationPackageVerifier.verify(rebuilt) as MigrationPackageVerification.Verified,
            MigrationImportLibrarySnapshot(),
        )
        assertTrue(ready is MigrationImportRead.Rejected)
        assertTrue((ready as MigrationImportRead.Rejected).reason.contains("versionUuid"))
    }

    @Test
    fun `practice clips round trip attached and detached with separate live occurrence offsets`() {
        val clip = attachedClip()
        val detached = detachedClip()
        val snapshot = MigrationPracticeClipExportSnapshot(listOf(clip, detached))
        val text = MigrationPracticeClipExport.encodePracticeClips(snapshot.clips)
        val decoded = MigrationPracticeClipExport.decodePracticeClips(text)
        assertEquals(snapshot.clips, decoded)
        // Live Occurrence identity is separate from the clip selection offsets.
        val decodedAttached = decoded.first { it.externalUuid == attachedClip().externalUuid }
        assertEquals(2, decodedAttached.utf16Start)
        assertEquals(10, decodedAttached.utf16End)
        assertEquals(5, decodedAttached.liveOccurrenceStart)
        assertEquals(MigrationPracticeClipExport.STATUS_ATTACHED, decodedAttached.status)
        val decodedDetached = decoded.first { it.externalUuid == detachedClip().externalUuid }
        assertEquals(MigrationPracticeClipExport.STATUS_DETACHED, decodedDetached.status)
        assertNull(decodedDetached.liveLineVersionUuid)
        assertNull(decodedDetached.liveLexemeUuid)
        assertNull(decodedDetached.liveOccurrenceStart)
        assertEquals("deleted-version", decodedDetached.sourceVersionUuid)
        assertNull(MigrationPracticeClipExport.rejectionReason(snapshot))

        val badDetached = detached.copy(liveLineVersionUuid = "x")
        assertTrue(
            MigrationPracticeClipExport.rejectionReason(
                MigrationPracticeClipExportSnapshot(listOf(badDetached)),
            ).orEmpty().contains("live"),
        )
        val duplicate = clip.copy()
        assertTrue(
            MigrationPracticeClipExport.rejectionReason(
                MigrationPracticeClipExportSnapshot(listOf(clip, duplicate)),
            ).orEmpty().contains("重复"),
        )
        val missingOccurrenceStart = clip.copy(liveOccurrenceStart = null)
        assertTrue(
            MigrationPracticeClipExport.rejectionReason(
                MigrationPracticeClipExportSnapshot(listOf(missingOccurrenceStart)),
            ).orEmpty().contains("liveOccurrenceStart"),
        )
    }

    @Test
    fun `grammar packs are version scoped and unbound markers are exported once`() {
        val first = MigrationImportFixtures.grammar().packs.single()
        val secondPack = first.copy(
            metadata = first.metadata.copy(versionUuid = "track-en-a-v2"),
        )
        val snapshot = MigrationGrammarExportSnapshot(
            packs = listOf(first, secondPack),
            unboundMarkers = listOf(
                ExportedUnboundGrammarMarker(
                    trackExternalUuid = MigrationImportFixtures.EN_A,
                    versionUuid = "track-en-a-v3",
                    lineKey = MigrationImportFixtures.EN_LINE,
                    pointKey = "point-unbound",
                    createdAt = 1_700_000_000_500L,
                ),
            ),
        )
        assertNull(MigrationGrammarExport.rejectionReason(snapshot))
        val sections = MigrationGrammarExport.sectionsOf(snapshot)
        val decoded = MigrationGrammarExport.decodeSnapshot(sections)
        assertEquals(snapshot, decoded)
        assertTrue(sections.getValue(MigrationSections.GRAMMAR_PACKS).contains("\"versionUuid\":\"track-en-a-v2\""))

        val duplicate = snapshot.copy(packs = listOf(first, first))
        assertTrue(
            MigrationGrammarExport.rejectionReason(duplicate).orEmpty().contains("重复"),
        )
        val duplicatedUnbound = snapshot.copy(
            unboundMarkers = snapshot.unboundMarkers + snapshot.unboundMarkers.single(),
        )
        assertTrue(
            MigrationGrammarExport.rejectionReason(duplicatedUnbound).orEmpty().contains("重复"),
        )
        val attachedPair = snapshot.copy(
            unboundMarkers = listOf(
                snapshot.unboundMarkers.single().copy(versionUuid = first.metadata.versionUuid),
            ),
        )
        assertTrue(
            MigrationGrammarExport.rejectionReason(attachedPair).orEmpty().contains("Grammar Pack"),
        )
        val blankScope = snapshot.copy(
            unboundMarkers = listOf(snapshot.unboundMarkers.single().copy(versionUuid = " ")),
        )
        assertTrue(
            MigrationGrammarExport.rejectionReason(blankScope).orEmpty().contains("versionUuid"),
        )
    }

    @Test
    fun `v2 content validation rejects every broken parent chain`() {
        val valid = validContent()
        assertNull(MigrationPackageValidation.rejection(valid))

        val unknownLineVersion = valid.copy(
            lyricLines = valid.lyricLines.map { it.copy(versionUuid = "missing-version") },
        )
        assertTrue(
            MigrationPackageValidation.rejection(unknownLineVersion)
                .orEmpty().contains("missing-version"),
        )

        val occurrenceWrongVersion = valid.copy(
            occurrences = valid.occurrences.map { it.copy(versionUuid = "missing-version") },
        )
        assertTrue(
            MigrationPackageValidation.rejection(occurrenceWrongVersion)
                .orEmpty().contains("missing-version"),
        )

        val missingActive = valid.copy(
            tracks = valid.tracks.map { it.copy(activeVersionUuid = "missing-active") },
        )
        assertTrue(
            MigrationPackageValidation.rejection(missingActive)
                .orEmpty().contains("missing-active"),
        )

        val packWrongVersion = valid.copy(
            grammarPacks = valid.grammarPacks.map {
                it.copy(metadata = it.metadata.copy(versionUuid = "missing-pack-version"))
            },
        )
        assertTrue(
            MigrationPackageValidation.rejection(packWrongVersion)
                .orEmpty().contains("missing-pack-version"),
        )

        val clipBadOccurrence = valid.copy(
            practiceClips = valid.practiceClips.map {
                if (it.status == MigrationPracticeClipExport.STATUS_ATTACHED) {
                    it.copy(liveOccurrenceStart = 999)
                } else {
                    it
                }
            },
        )
        assertTrue(
            MigrationPackageValidation.rejection(clipBadOccurrence)
                .orEmpty().contains("999"),
        )

        val audioMissingTrack = valid.copy(
            audioFiles = valid.audioFiles.map { it.copy(trackUuid = "missing-audio-track") },
        )
        assertTrue(
            MigrationPackageValidation.rejection(audioMissingTrack)
                .orEmpty().contains("missing-audio-track"),
        )
    }

    @Test
    fun `full package accepts IPA and READING but rejects language-incompatible overrides`() {
        val valid = validContent()
        val withPronunciation = valid.copy(
            userContent = valid.userContent.map { entry ->
                if (entry.externalUuid == MigrationImportFixtures.EN_LEXEME) {
                    entry.copy(
                        overrides = entry.overrides + listOf(
                            ExportedUserOverride(
                                UserOverrideField.IPA.storageKey,
                                "/ˈlɪŋɡə/",
                                MigrationImportFixtures.REVIEWED_AT,
                            ),
                        ),
                    )
                } else {
                    entry
                }
            },
        )
        assertNull(MigrationPackageValidation.rejection(withPronunciation))

        val incompatible = valid.copy(
            userContent = listOf(
                ExportedUserContent(
                    externalUuid = MigrationImportFixtures.EN_LEXEME,
                    note = null,
                    familiarity = "UNKNOWN",
                    hidden = false,
                    tags = emptyList(),
                    overrides = listOf(
                        ExportedUserOverride(
                            UserOverrideField.READING.storageKey,
                            "よみ",
                            MigrationImportFixtures.REVIEWED_AT,
                        ),
                    ),
                    updatedAt = null,
                ),
            ),
        )
        assertTrue(
            MigrationPackageValidation.rejection(incompatible)
                .orEmpty().contains("不适用于语言 en"),
        )

        val unknownField = valid.copy(
            userContent = listOf(
                ExportedUserContent(
                    externalUuid = MigrationImportFixtures.EN_LEXEME,
                    note = null,
                    familiarity = "UNKNOWN",
                    hidden = false,
                    tags = emptyList(),
                    overrides = listOf(
                        ExportedUserOverride("", "x", MigrationImportFixtures.REVIEWED_AT),
                    ),
                    updatedAt = null,
                ),
            ),
        )
        assertNotNull(MigrationPackageValidation.rejection(unknownField))
    }

    @Test
    fun `oversized version source section is rejected cleanly and never truncated`() {
        val hugeSource = "a".repeat(MAX_JSON_CHARS)
        val hugeSection = MigrationTrackExport.encodeLyricVersions(
            listOf(
                ExportedLyricVersion(
                    trackUuid = "track-huge",
                    versionUuid = "version-huge",
                    displayName = "huge",
                    fileName = "huge.lrc",
                    primaryLanguage = "en",
                    isMixedLanguage = false,
                    splitRule = "NONE",
                    separator = null,
                    contentFingerprint = null,
                    createdAt = 1L,
                    sourceText = hugeSource,
                ),
            ),
        )
        assertTrue(hugeSection.length > MAX_JSON_CHARS)
        val sections = linkedMapOf(MigrationSections.LYRIC_VERSIONS to hugeSection)
        val result = MigrationManifestCodec.encode(
            MigrationPackage(
                manifest = MigrationManifest(
                    exportedAt = 1_700_000_000_000L,
                    appVersionName = "size-test",
                    appVersionCode = 1L,
                    checksums = MigrationChecksums.compute(sections),
                    dataSummary = MigrationDataSummary(lyricVersions = 1),
                    mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
                ),
                sections = sections,
            ),
        )
        val rejected = result as? MigrationPackageEncode.Rejected
            ?: throw AssertionError("oversized section was accepted: $result")
        assertTrue(rejected.reason.contains(MigrationSections.LYRIC_VERSIONS))
        assertTrue(rejected.reason.contains("上限"))
        assertTrue(rejected.reason.contains("不会截断"))
        assertEquals(MAX_JSON_CHARS, hugeSource.length)
    }

    @Test
    fun `oversized snapshot is rejected by the assembler before any package exists`() = runBlocking {
        val hugeSource = "s".repeat(MAX_JSON_CHARS)
        val hugeTrackSnapshot = MigrationTrackExportSnapshot(
            tracks = listOf(
                ExportedTrack(
                    externalUuid = "track-huge",
                    title = "Huge",
                    artist = null,
                    durationMs = 1_000L,
                    primaryLanguage = "en",
                    isMixedLanguage = false,
                    sourceFingerprint = "fp-huge",
                    createdAt = 1L,
                    mediaSources = emptyList(),
                ),
            ),
            lyricLines = emptyList(),
            lyricVersions = listOf(
                ExportedLyricVersion(
                    trackUuid = "track-huge",
                    versionUuid = "track-huge",
                    displayName = "huge",
                    fileName = null,
                    primaryLanguage = "en",
                    isMixedLanguage = false,
                    splitRule = "LEGACY",
                    separator = null,
                    contentFingerprint = null,
                    createdAt = 1L,
                    sourceText = hugeSource,
                ),
            ),
        )
        val assembler = MigrationPackageAssembler(
            tracks = object : MigrationTrackExportSource {
                override suspend fun snapshot() = hugeTrackSnapshot
            },
            lexemes = object : MigrationLexemeExportSource {
                override suspend fun snapshot() =
                    MigrationLexemeExportSnapshot(emptyList(), emptyList(), emptyList())
            },
            userContent = object : MigrationUserContentExportSource {
                override suspend fun snapshot() =
                    MigrationUserContentExportSnapshot(emptyList())
            },
            review = object : MigrationReviewExportSource {
                override suspend fun snapshot() =
                    MigrationReviewExportSnapshot(emptyList(), emptyList())
            },
            grammar = object : MigrationGrammarExportSource {
                override suspend fun snapshot() = MigrationGrammarExportSnapshot(emptyList())
            },
            audio = MigrationAudioPackager(
                source = object : MigrationAudioExportSource {
                    override suspend fun candidates() = emptyList<ExportedAudioCandidate>()
                },
                reader = object : MigrationAudioReader {
                    override fun displayName(locator: String): String? = null
                    override fun byteSize(locator: String): Long? = null
                    override fun open(locator: String): java.io.InputStream? = null
                },
            ),
            appIdentity = MigrationAppIdentity("size-test", 1L),
            now = { 1_700_000_000_000L },
        )
        val result = assembler.assemble(MigrationMediaPolicy.METADATA_ONLY)
        val rejected = result as? MigrationPackageAssemblyResult.Rejected
            ?: throw AssertionError("oversized snapshot was accepted: $result")
        assertTrue(rejected.reason.contains("上限"))
        assertTrue(hugeTrackSnapshot.lyricVersions.single().sourceText == hugeSource)
    }

    @Test
    fun `document over the shared limit is rejected before publishing`() {
        val chunk = "a".repeat(2_800_000)
        val tracks = MigrationTrackExport.encodeTracks(
            listOf(
                ExportedTrack(
                    externalUuid = "track-huge",
                    title = chunk,
                    artist = null,
                    durationMs = 1_000L,
                    primaryLanguage = "en",
                    isMixedLanguage = false,
                    sourceFingerprint = "fp-huge",
                    createdAt = 1L,
                    mediaSources = emptyList(),
                ),
            ),
        )
        val packs = MigrationLexemeExport.encodeLanguagePacks(
            listOf(
                ExportedLanguagePack(
                    language = "en",
                    version = "2024.10",
                    sizeBytes = 1L,
                    license = chunk,
                    installationState = "INSTALLED",
                    updatedAt = 1L,
                ),
            ),
        )
        assertTrue(tracks.length < MAX_JSON_CHARS)
        assertTrue(packs.length < MAX_JSON_CHARS)
        val sections = linkedMapOf(
            MigrationSections.TRACKS to tracks,
            MigrationSections.LANGUAGE_PACKS to packs,
        )
        val result = MigrationManifestCodec.encode(
            MigrationPackage(
                manifest = MigrationManifest(
                    exportedAt = 1_700_000_000_000L,
                    appVersionName = "size-test",
                    appVersionCode = 1L,
                    checksums = MigrationChecksums.compute(sections),
                    dataSummary = MigrationDataSummary(tracks = 1, languagePacks = 1),
                    mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
                ),
                sections = sections,
            ),
        )
        val rejected = result as? MigrationPackageEncode.Rejected
            ?: throw AssertionError("oversized document was accepted")
        assertTrue(rejected.reason.contains("上限"))
        assertTrue(rejected.reason.contains("不会截断"))
    }

    @Test
    fun `a near-limit document still encodes and decodes without trimming source text`() {
        val licenseLength = MAX_JSON_CHARS - 120_000
        val license = "b".repeat(licenseLength)
        val packs = MigrationLexemeExport.encodeLanguagePacks(
            listOf(
                ExportedLanguagePack(
                    language = "en",
                    version = "2024.10",
                    sizeBytes = licenseLength.toLong(),
                    license = license,
                    installationState = "INSTALLED",
                    updatedAt = 1L,
                ),
            ),
        )
        val sections = linkedMapOf(MigrationSections.LANGUAGE_PACKS to packs)
        val packageValue = MigrationPackage(
            manifest = MigrationManifest(
                exportedAt = 1_700_000_000_000L,
                appVersionName = "size-test",
                appVersionCode = 1L,
                checksums = MigrationChecksums.compute(sections),
                dataSummary = MigrationDataSummary(languagePacks = 1),
                mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
            ),
            sections = sections,
        )
        val encoded = MigrationManifestCodec.encode(packageValue) as MigrationPackageEncode.Valid
        assertTrue(encoded.text.length <= MAX_JSON_CHARS)
        assertTrue(encoded.text.length > MAX_JSON_CHARS - 200_000)
        val decoded = MigrationManifestCodec.decode(encoded.text) as MigrationPackageDecode.Valid
        val restored = MigrationLexemeExport.decodeLanguagePacks(
            decoded.migrationPackage.sections.getValue(MigrationSections.LANGUAGE_PACKS),
        ).single()
        assertEquals(licenseLength, restored.license.length)
        assertEquals(license, restored.license)
        assertFalse(encoded.text.contains("truncated"))
    }

    private fun attachedClip() = ExportedPracticeClip(
        externalUuid = "clip-live",
        trackUuid = MigrationImportFixtures.EN_A,
        sourceVersionUuid = MigrationImportFixtures.EN_A,
        lineKey = MigrationImportFixtures.EN_LINE,
        lineOrder = 1,
        contextText = "Every memory seems to linger",
        utf16Start = 2,
        utf16End = 10,
        selectedText = "memory",
        name = "live clip",
        source = "外部标注",
        estimated = true,
        startMs = 1_000L,
        endMs = 2_000L,
        createdAt = 1_700_000_000_300L,
        status = MigrationPracticeClipExport.STATUS_ATTACHED,
        liveLineVersionUuid = MigrationImportFixtures.EN_A,
        liveLexemeUuid = MigrationImportFixtures.EN_LEXEME,
        liveOccurrenceStart = 5,
    )

    private fun detachedClip() = ExportedPracticeClip(
        externalUuid = "clip-detached",
        trackUuid = MigrationImportFixtures.EN_A,
        sourceVersionUuid = "deleted-version",
        lineKey = MigrationImportFixtures.EN_LINE,
        lineOrder = 1,
        contextText = "old context",
        utf16Start = null,
        utf16End = null,
        selectedText = null,
        name = "detached clip",
        source = "歌曲精听",
        estimated = false,
        startMs = 3_000L,
        endMs = 4_500L,
        createdAt = 1_700_000_000_400L,
        status = MigrationPracticeClipExport.STATUS_DETACHED,
    )

    private fun validContent(): MigrationPackageValidation.Content {
        val tracks = MigrationImportFixtures.tracks()
        val lexemes = MigrationImportFixtures.lexemes()
        val grammar = MigrationImportFixtures.grammar()
        val review = MigrationImportFixtures.review()
        val userContent = MigrationImportFixtures.userContent()
        val audio = MigrationImportFixtures.audio(false)
        val occurrence = lexemes.occurrences.first()
        val clip = attachedClip().copy(
            liveLineVersionUuid = occurrence.versionUuid,
            liveLexemeUuid = occurrence.lexemeUuid,
            liveOccurrenceStart = occurrence.utf16Start,
            lineKey = occurrence.lineKey,
        )
        return MigrationPackageValidation.Content(
            tracks = tracks.tracks,
            lyricVersions = tracks.lyricVersions,
            lyricLines = tracks.lyricLines,
            lexemes = lexemes.lexemes,
            occurrences = lexemes.occurrences,
            languagePacks = lexemes.languagePacks,
            reviewStates = review.states,
            reviewEvents = review.events,
            grammarPacks = grammar.packs,
            unboundGrammarMarkers = grammar.unboundMarkers,
            practiceClips = listOf(clip, detachedClip()),
            userContent = userContent.entries,
            audioFiles = audio,
        )
    }

    private fun v2PackageText(sections: Map<String, String>): String {
        val summary = MigrationDataSummary.fromSections(sections)
            ?: throw AssertionError("sections are not JSON arrays")
        return (MigrationManifestCodec.encode(
            MigrationPackage(
                manifest = MigrationManifest(
                    exportedAt = 1_700_000_000_000L,
                    appVersionName = "v2-test",
                    appVersionCode = 1L,
                    checksums = MigrationChecksums.compute(sections),
                    dataSummary = summary,
                    mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
                ),
                sections = sections,
            ),
        ) as MigrationPackageEncode.Valid).text
    }
}
