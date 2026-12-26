package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.data.grammarPointKey
import com.lyricautopsy.app.grammar.GRAMMAR_PACK_SCHEMA_VERSION
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Shared, spec-shaped fixtures for the T17 import seams (unit tests only). */
internal object MigrationImportFixtures {
    const val EN_A = "track-en-a"
    const val EN_B = "track-en-b"
    const val JA_A = "track-ja-a"
    const val MIXED = "track-mixed"
    const val EN_LEXEME = "lexeme-linger"
    const val JA_LEXEME = "lexeme-nokoru"
    const val EN_LINE = "en|Every memory seems to linger|1"
    const val JA_LINE = "ja|雨が残る|1"
    const val AUDIO_EN_A = "content://fixture/audio/en-a"
    const val AUDIO_JA_A = "content://fixture/audio/ja-a"
    const val MISSING_AUDIO = "content://fixture/audio/missing"
    const val AUDIO_ENTRY_EN = "audio/$EN_A.mp3"
    const val AUDIO_ENTRY_JA = "audio/$JA_A.mp3"
    const val EXPORTED_AT = 1_700_009_000_000L
    const val CREATED_AT = 1_700_000_000_000L
    const val REVIEWED_AT = 1_700_000_100_000L
    const val DUE_AT = 1_700_086_400_000L

    fun tracks(duplicateUuid: Boolean = false) = MigrationTrackExportSnapshot(
        tracks = listOf(
            track(EN_A, "Every memory lingers", "en", AUDIO_EN_A),
            track(EN_B, "Linger Again", "en", null),
            track(JA_A, "雨が残る", "ja", AUDIO_JA_A),
            track(MIXED, "Linger が残る", "en", null),
        ),
        lyricVersions = listOf(
            version(EN_A, EN_A, "en", false),
            version(EN_B, EN_B, "en", false),
            version(JA_A, JA_A, "ja", false),
            version(MIXED, MIXED, "en", true),
        ),
        lyricLines = listOf(
            line(EN_A, EN_LINE, "en", 1, "Every memory seems to linger"),
            line(EN_B, "en|One more words that linger|1", "en", 1, "One more words that linger"),
            line(JA_A, JA_LINE, "ja", 1, "雨が残る"),
            line(MIXED, "en|linger|1", "en", 1, "linger"),
            line(MIXED, "ja|残る|2", "ja", 2, "残る"),
        ),
    ).let { original ->
        if (!duplicateUuid) original else original.copy(
            tracks = original.tracks + original.tracks.first().copy(title = "duplicate uuid"),
        )
    }

    fun lexemes(duplicateUuid: Boolean = false) = MigrationLexemeExportSnapshot(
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
                createdAt = CREATED_AT,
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
                createdAt = CREATED_AT,
            ),
        ).let { list -> if (duplicateUuid) list + list.first().copy(normalizedForm = "lingering") else list },
        occurrences = listOf(
            occurrence(EN_LEXEME, EN_A, EN_LINE, "Every memory seems to linger", "linger"),
            occurrence(JA_LEXEME, JA_A, JA_LINE, "雨が残る", "残る"),
        ),
        languagePacks = listOf(
            ExportedLanguagePack("en", "2024.10", 1_024L, "fixture-license", "INSTALLED", CREATED_AT),
            ExportedLanguagePack("ja", "2024.10", 2_048L, "fixture-license", "INSTALLED", CREATED_AT),
        ),
    )

    fun review() = MigrationReviewExportSnapshot(
        states = listOf(
            ExportedReviewState(EN_LEXEME, "KNOW", REVIEWED_AT, DUE_AT, 2, REVIEWED_AT),
        ),
        events = listOf(
            ExportedReviewEvent(
                EN_LEXEME, "event-en-1", "FUZZY", "KNOW", true, true,
                REVIEWED_AT, 1_200L, "v1",
            ),
        ),
    )

    fun grammar() = MigrationGrammarExportSnapshot(
        packs = listOf(
            ExportedGrammarPack(
                metadata = ExportedGrammarPackMetadata(
                    trackExternalUuid = EN_A,
                    schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
                    source = "external-llm-request",
                    model = "fixture-model",
                    promptVersion = "fixture-prompt-v1",
                    explanationLanguage = "zh",
                    lyricsFingerprint = "lyrics-$EN_A",
                    trackFingerprint = "fp-$EN_A",
                    primaryLanguage = "en",
                    batchIndex = 1,
                    batchTotal = 1,
                    packGeneratedAt = CREATED_AT,
                    importedAt = REVIEWED_AT,
                ),
                lines = listOf(
                    ExportedGrammarLine(
                        lineKey = EN_LINE,
                        lineOrder = 1,
                        text = "Every memory seems to linger",
                        textHash = "echo-hash",
                        language = "en",
                        points = listOf(
                            ExportedGrammarPoint(
                                type = "tense",
                                quote = "linger",
                                explanation = "关于 linger 的语法说明",
                                order = 1,
                                pointKey = grammarPointKey(EN_LINE, "tense", "linger", 1),
                            ),
                        ),
                    ),
                ),
                hiddenPointKeys = emptyList(),
                stateAtExport = "READY",
            ),
        ),
    )

    fun userContent() = MigrationUserContentExportSnapshot(
        entries = listOf(
            ExportedUserContent(
                externalUuid = EN_LEXEME,
                note = "分享给两首英文歌",
                familiarity = Familiarity.LEARNING.storageKey,
                hidden = false,
                tags = listOf("grammar", "review"),
                overrides = listOf(
                    ExportedUserOverride(UserOverrideField.MEANING.storageKey, "逗留", REVIEWED_AT),
                ),
                updatedAt = REVIEWED_AT,
            ),
        ),
    )

    fun audio(withPackedFiles: Boolean): List<ExportedAudioFile> = listOf(
        audioFile(EN_A, AUDIO_EN_A, AUDIO_ENTRY_EN, if (withPackedFiles) "english audio" else null),
        audioFile(JA_A, AUDIO_JA_A, AUDIO_ENTRY_JA, if (withPackedFiles) "japanese audio" else null),
        audioFile(MIXED, MISSING_AUDIO, null, null),
    )

    /** Builds a fully verified package through the same assembler/verifier T16.10 uses. */
    suspend fun verified(
        duplicateTrackUuid: Boolean = false,
        duplicateLexemeUuid: Boolean = false,
        withPackedFiles: Boolean = false,
    ): MigrationPackageVerification.Verified {
        val files = audio(withPackedFiles)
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
                override suspend fun snapshot() = tracks(false)
            },
            lexemes = object : MigrationLexemeExportSource {
                override suspend fun snapshot() = lexemes(false)
            },
            userContent = object : MigrationUserContentExportSource {
                override suspend fun snapshot() = userContent()
            },
            review = object : MigrationReviewExportSource {
                override suspend fun snapshot() = review()
            },
            grammar = object : MigrationGrammarExportSource {
                override suspend fun snapshot() = grammar()
            },
            audio = audio,
            appIdentity = MigrationAppIdentity("1.10.0-import", 1_100L),
            now = { EXPORTED_AT },
        ).assemble(
            if (withPackedFiles) MigrationMediaPolicy.WITH_AUDIO else MigrationMediaPolicy.METADATA_ONLY,
        )
        require(result is MigrationPackageAssemblyResult.Ready) { "fixture rejected: $result" }
        // Ticket 21 keeps this fixture on the v2 shape so the existing reader
        // and restore tests continue exercising older-package compatibility.
        val sections = LinkedHashMap<String, String>()
        MigrationSections.ALL_V2.forEach { section ->
            sections[section] = result.assembly.packageValue.sections.getValue(section)
        }
        if (duplicateTrackUuid) {
            // Duplicate-identity fixtures are injected after assembly so the
            // strict v2 assembler cannot hide the reader's blocking conflict.
            sections[MigrationSections.TRACKS] =
                MigrationTrackExport.encodeTracks(tracks(true).tracks)
        }
        if (duplicateLexemeUuid) {
            sections[MigrationSections.LEXEMES] =
                MigrationLexemeExport.encodeLexemes(lexemes(true).lexemes)
        }
        sections[MigrationSections.AUDIO_FILES] = MigrationAudioExport.encodeAudioFiles(files)
        // Re-hash the overridden section through the codec's own checksum so
        // verification sees exactly the records the preview will see.
        val rebuilt = rebuildWithSections(
            result.assembly.packageValue,
            sections,
            MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION,
        )
        val text = requireNotNull(
            (MigrationManifestCodec.encode(rebuilt) as? MigrationPackageEncode.Valid)?.text,
        ) { "rebuilt fixture was rejected" }
        val bytes = ByteArrayOutputStream().use { output ->
            if (withPackedFiles) {
                MigrationPackageContainer.write(
                    output,
                    text,
                    listOf(
                        AUDIO_ENTRY_EN to "english audio".toByteArray(),
                        AUDIO_ENTRY_JA to "japanese audio".toByteArray(),
                    ),
                )
            } else {
                output.write(text.toByteArray(Charsets.UTF_8))
            }
            output.toByteArray()
        }
        return (MigrationPackageVerifier.verify { ByteArrayInputStream(bytes) }
            as? MigrationPackageVerification.Verified)
            ?: throw AssertionError("fixture did not verify")
    }

    private fun rebuildWithSections(
        original: MigrationPackage,
        sections: Map<String, String>,
        schemaVersion: Int = MIGRATION_PACKAGE_SCHEMA_VERSION,
    ): MigrationPackage {
        val summary = MigrationDataSummary.fromSections(sections, schemaVersion)
            ?: throw AssertionError("fixture sections are not arrays")
        return MigrationPackage(
            manifest = original.manifest.copy(
                schemaVersion = schemaVersion,
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary,
            ),
            sections = sections,
        )
    }

    private fun version(
        trackUuid: String,
        versionUuid: String,
        language: String?,
        mixed: Boolean,
    ) = ExportedLyricVersion(
        trackUuid = trackUuid,
        versionUuid = versionUuid,
        displayName = "原有歌词",
        fileName = null,
        primaryLanguage = language,
        isMixedLanguage = mixed,
        splitRule = "LEGACY",
        separator = null,
        contentFingerprint = null,
        createdAt = CREATED_AT,
        sourceText = null,
    )

    private fun track(
        uuid: String,
        title: String,
        language: String?,
        locator: String?,
    ) = ExportedTrack(
        externalUuid = uuid,
        title = title,
        artist = "Fixture Artist",
        durationMs = 120_000L,
        primaryLanguage = language,
        isMixedLanguage = uuid == MIXED,
        sourceFingerprint = "fp-$uuid",
        createdAt = CREATED_AT,
        mediaSources = locator?.let {
            listOf(
                ExportedMediaSource(
                    sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                    locator = MigrationTrackExport.exportedLocator(it),
                    healthState = "HEALTHY",
                    permissionState = "persisted",
                    permissionDetail = null,
                    createdAt = CREATED_AT,
                ),
            )
        }.orEmpty(),
    )

    private fun line(
        trackUuid: String,
        lineKey: String,
        language: String,
        order: Int,
        text: String,
    ) = ExportedLyricLine(
        trackUuid = trackUuid,
        lineKey = lineKey,
        language = language,
        lineOrder = order,
        rawText = "[$order]$text",
        rawStartTimeMs = order * 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = order,
        normalizedText = text,
        startTimeMs = order * 1_000L,
        endTimeMs = (order + 1) * 1_000L,
        timingSource = "DERIVED",
        validityState = "VALID",
        inlineTimingMs = null,
    )

    private fun occurrence(
        lexemeUuid: String,
        trackUuid: String,
        lineKey: String,
        lineText: String,
        surface: String,
    ) = ExportedOccurrence(
        lexemeUuid = lexemeUuid,
        trackUuid = trackUuid,
        lineKey = lineKey,
        language = if (lexemeUuid == EN_LEXEME) "en" else "ja",
        surface = surface,
        utf16Start = lineText.indexOf(surface),
        utf16End = lineText.indexOf(surface) + surface.length,
        contextualMeaning = "上下文：$surface",
        provenance = "CONTEXT",
        createdAt = CREATED_AT,
    )

    private fun audioFile(
        trackUuid: String,
        locator: String,
        entryName: String?,
        bytes: String?,
    ) = if (bytes != null) {
        ExportedAudioFile(
            trackUuid = trackUuid,
            sourceLocator = MigrationTrackExport.exportedLocator(locator),
            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
            originalFileName = "song.mp3",
            entryName = entryName,
            byteSize = bytes.toByteArray().size.toLong(),
            sha256 = MigrationChecksums.sha256(bytes),
            status = MigrationAudioExport.INCLUDED,
            reason = null,
        )
    } else {
        ExportedAudioFile(
            trackUuid = trackUuid,
            sourceLocator = MigrationTrackExport.exportedLocator(locator),
            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
            originalFileName = null,
            entryName = null,
            byteSize = 0L,
            sha256 = null,
            status = MigrationAudioExport.MISSING,
            reason = "音频文件已不存在，导入后需要重新关联（relink）音频",
        )
    }
}
