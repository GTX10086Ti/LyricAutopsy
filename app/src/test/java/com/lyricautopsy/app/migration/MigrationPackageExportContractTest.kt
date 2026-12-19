package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.GRAMMAR_PACK_SOURCE_EXTERNAL_LLM
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.data.grammarPointKey
import com.lyricautopsy.app.grammar.GRAMMAR_PACK_SCHEMA_VERSION
import com.lyricautopsy.app.grammar.GrammarPackState
import com.lyricautopsy.app.usercontent.JsonException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * T16.10 — contract tests over the *exported* migration package.
 *
 * T16.1 tested the Manifest codec alone and T16.8/T16.9 tested the assembler
 * and controller in isolation. This class drives those same public seams with
 * the representative fixtures named in the spec — two English songs sharing
 * `linger`, two Japanese songs sharing `残る` / surface `残って`, a mixed-language
 * song, plus duplicate-identity, empty, missing-audio, corrupted and
 * incompatible-version cases — and checks that the bytes a learner saves can
 * be decoded, re-hashed and recognised by the seam T17 will consume.
 *
 * No T17 import/merge/replace behaviour is implemented or assumed here.
 */
class MigrationPackageExportContractTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    // ---------------------------------------------------------------------
    // AC1/AC2 — complete fixture: Manifest, checksums, UUIDs and provenance
    // ---------------------------------------------------------------------

    @Test
    fun `a complete metadata-only package verifies and preserves every stable identity`() = runBlocking {
        val input = fixture()
        val assembly = ready(assembler(input).assemble(MigrationMediaPolicy.METADATA_ONLY))
        val verified = verified(assembly.packageText)

        assertEquals(MIGRATION_PACKAGE_FORMAT, verified.packageValue.manifest.format)
        assertEquals(MIGRATION_PACKAGE_SCHEMA_VERSION, verified.packageValue.manifest.schemaVersion)
        assertEquals(APP_VERSION_NAME, verified.packageValue.manifest.appVersionName)
        assertEquals(APP_VERSION_CODE, verified.packageValue.manifest.appVersionCode)
        assertEquals(EXPORTED_AT, verified.packageValue.manifest.exportedAt)
        assertEquals(MigrationMediaPolicy.METADATA_ONLY, verified.packageValue.manifest.mediaPolicy)
        assertEquals(MigrationSections.ALL, verified.sections.map { it.name })
        assertEquals(assembly.packageValue.manifest.checksums.keys, assembly.packageValue.sections.keys)
        verified.sections.forEach { section ->
            assertEquals(
                assembly.packageValue.manifest.checksums.getValue(section.name),
                section.sha256,
            )
            assertEquals(
                assembly.packageValue.manifest.dataSummary.countFor(section.name),
                section.entryCount,
            )
        }

        // A T17 reader can decode the exact text that was assembled, without
        // recomputing or trusting any value from the writer.
        val decoded = MigrationManifestCodec.decode(assembly.packageText) as? MigrationPackageDecode.Valid
            ?: throw AssertionError("complete package was not decodable")
        assertEquals(assembly.packageValue, decoded.migrationPackage)

        // Every identity is the exported UUID / stable line key, never a row id.
        assertEquals(input.tracks.tracks, MigrationTrackExport.decodeTracks(section(decoded, MigrationSections.TRACKS)))
        assertEquals(input.tracks.lyricLines, MigrationTrackExport.decodeLyricLines(section(decoded, MigrationSections.LYRIC_LINES)))
        assertEquals(input.lexemes, MigrationLexemeExport.decodeSnapshot(decoded.migrationPackage.sections))
        assertEquals(input.review, MigrationReviewExport.decodeSnapshot(decoded.migrationPackage.sections))
        assertEquals(input.grammar, MigrationGrammarExport.decodeSnapshot(decoded.migrationPackage.sections))
        assertEquals(input.userContent, MigrationUserContentExport.decodeSnapshot(decoded.migrationPackage.sections))
        assertEquals(
            listOf(EN_A_TRACK, EN_B_TRACK, JA_A_TRACK, JA_B_TRACK, MIXED_TRACK),
            MigrationTrackExport.decodeTracks(section(decoded, MigrationSections.TRACKS)).map { it.externalUuid },
        )
        assertEquals(
            listOf(EN_LEXEME, JA_LEXEME),
            MigrationLexemeExport.decodeLexemes(section(decoded, MigrationSections.LEXEMES)).map { it.externalUuid },
        )
        assertEquals(
            listOf("fp-$EN_A_TRACK", "fp-$EN_B_TRACK", "fp-$JA_A_TRACK", "fp-$JA_B_TRACK", "fp-$MIXED_TRACK"),
            MigrationTrackExport.decodeTracks(section(decoded, MigrationSections.TRACKS)).map { it.sourceFingerprint },
        )
        listOf("lexemeId", "trackId", "lineKeyId", "eventId", "mediaSourceId").forEach { localId ->
            assertFalse("stable export leaked a local id: $localId", assembly.packageText.contains("\"$localId\""))
        }
    }

    @Test
    fun `the shared English Japanese and mixed language fixtures stay distinguishable`() = runBlocking {
        val assembly = ready(assembler(fixture()).assemble(MigrationMediaPolicy.METADATA_ONLY))
        val tracks = MigrationTrackExport.decodeTracks(section(assembly.packageText, MigrationSections.TRACKS))
        val lines = MigrationTrackExport.decodeLyricLines(section(assembly.packageText, MigrationSections.LYRIC_LINES))
        val lexemes = MigrationLexemeExport.decodeLexemes(section(assembly.packageText, MigrationSections.LEXEMES))
        val occurrences = MigrationLexemeExport.decodeOccurrences(section(assembly.packageText, MigrationSections.OCCURRENCES))

        assertEquals(
            2,
            occurrences.count {
                it.lexemeUuid == EN_LEXEME && it.surface == "linger" &&
                    it.trackUuid in setOf(EN_A_TRACK, EN_B_TRACK)
            },
        )
        assertEquals("残る", lexemes.single { it.language == "ja" }.normalizedForm)
        assertEquals(
            listOf("残る", "残って"),
            occurrences.filter {
                it.lexemeUuid == JA_LEXEME && it.trackUuid in setOf(JA_A_TRACK, JA_B_TRACK)
            }.map { it.surface },
        )
        assertTrue(tracks.single { it.externalUuid == MIXED_TRACK }.isMixedLanguage)
        assertEquals(
            setOf("en", "ja"),
            lines.filter { it.trackUuid == MIXED_TRACK }.map { it.language }.toSet(),
        )
        assertEquals(
            setOf(EN_LEXEME, JA_LEXEME),
            occurrences.filter { it.trackUuid == MIXED_TRACK }.map { it.lexemeUuid }.toSet(),
        )
    }

    @Test
    fun `grammar valid wrong-fingerprint invalid-quote and stale fixtures survive as data`() = runBlocking {
        val input = fixture()
        val assembly = ready(assembler(input).assemble(MigrationMediaPolicy.METADATA_ONLY))
        val packs = MigrationGrammarExport.decodeSnapshot(assembly.packageValue.sections).packs

        assertEquals(input.grammar.packs, packs)
        assertEquals(
            listOf("READY", "STALE", "READY", "STALE"),
            packs.map { it.stateAtExport },
        )
        assertEquals("linger", packs[0].lines.single().points.single().quote)
        assertEquals("wrong-fingerprint", packs[1].metadata.lyricsFingerprint)
        // The invalid quote is deliberately preserved: T16.10/T17 must not
        // silently repair producer data, and the real T14.5 quote check runs
        // against the restored lyrics during import, not during export.
        assertEquals("残らない", packs[2].lines.single().points.single().quote)
        assertEquals("old-lyrics-$JA_B_TRACK", packs[3].metadata.lyricsFingerprint)
        assertEquals(
            GrammarPackState.READY,
            MigrationGrammarExport.deriveState(packs[0], "lyrics-$EN_A_TRACK", setOf(packs[0].lines.single().lineKey)),
        )
        assertEquals(
            GrammarPackState.STALE,
            MigrationGrammarExport.deriveState(packs[1], "lyrics-$EN_B_TRACK", setOf(packs[1].lines.single().lineKey)),
        )
        assertEquals(
            GrammarPackState.STALE,
            MigrationGrammarExport.deriveState(packs[3], "lyrics-$JA_B_TRACK", setOf(packs[3].lines.single().lineKey)),
        )
    }

    // ---------------------------------------------------------------------
    // Empty / duplicate-identity / corrupted / unsupported fixtures
    // ---------------------------------------------------------------------

    @Test
    fun `an empty library is rejected instead of producing a package`() = runBlocking {
        val empty = Fixture(
            tracks = MigrationTrackExportSnapshot(emptyList(), emptyList()),
            lexemes = MigrationLexemeExportSnapshot(emptyList(), emptyList(), emptyList()),
            review = MigrationReviewExportSnapshot(emptyList(), emptyList()),
            grammar = MigrationGrammarExportSnapshot(emptyList()),
            userContent = MigrationUserContentExportSnapshot(emptyList()),
            audioCandidates = emptyList(),
            audioBytes = emptyMap(),
        )
        val result = assembler(empty).assemble(MigrationMediaPolicy.METADATA_ONLY)
        val reason = (result as? MigrationPackageAssemblyResult.Rejected
            ?: throw AssertionError("empty library was accepted: $result")).reason
        assertTrue("real reason: $reason", reason.contains("空"))
    }

    @Test
    fun `a duplicate UUID fixture is rejected by the read seam instead of being merged`() = runBlocking {
        val original = fixture()
        val duplicated = original.copy(
            lexemes = original.lexemes.copy(
                lexemes = original.lexemes.lexemes + original.lexemes.lexemes.first().copy(
                    normalizedForm = "lingering",
                    displayForm = "lingering",
                ),
            ),
        )
        // v2 assembly proves cross-section identity rules before encoding, so
        // duplicate stable ids are refused at export instead of publishing a
        // backup T17 could only reject.
        val result = assembler(duplicated).assemble(MigrationMediaPolicy.METADATA_ONLY)
        val reason = (result as? MigrationPackageAssemblyResult.Rejected
            ?: throw AssertionError("duplicate UUID fixture was accepted: $result")).reason
        assertTrue(
            "real reason: $reason",
            reason.contains("externalUuid 重复") && reason.contains(EN_LEXEME),
        )
    }

    @Test
    fun `a tampered section an incompatible version and a forged audio entry are refused`() = runBlocking {
        val input = fixture()
        // A plain-text package is used for the Manifest fixtures so the
        // verifier reaches checksum and version checks before container checks.
        val metadata = ready(assembler(input).assemble(MigrationMediaPolicy.METADATA_ONLY))
        val withAudio = ready(assembler(input).assemble(MigrationMediaPolicy.WITH_AUDIO))

        // Section texts are JSON strings inside the outer JSON, so the field
        // quotes are backslash-escaped in the exported bytes.
        val tampered = MigrationPackageVerifier.verify(
            metadata.packageText.replace(
                "\\\"normalizedForm\\\":\\\"linger\\\"",
                "\\\"normalizedForm\\\":\\\"lingar\\\"",
            ),
        ) as? MigrationPackageVerification.Rejected
            ?: throw AssertionError("tampered manifest was accepted")
        assertTrue("real reason: ${tampered.reason}", tampered.reason.contains(MigrationSections.LEXEMES))
        assertTrue("real reason: ${tampered.reason}", tampered.reason.contains("校验和"))

        val incompatible = MigrationPackageVerifier.verify(
            metadata.packageText.replaceFirst(
                Regex("\"schemaVersion\":\\d+"),
                "\"schemaVersion\":99",
            ),
        ) as? MigrationPackageVerification.Rejected
            ?: throw AssertionError("incompatible schema was accepted")
        assertTrue("real reason: ${incompatible.reason}", incompatible.reason.contains("schemaVersion"))

        val declared = MigrationAudioExport.decodeSection(withAudio.packageValue.sections)
            .first { it.status == MigrationAudioExport.INCLUDED }
        val forgedAudio = ByteArrayOutputStream().use { output ->
            MigrationPackageContainer.write(
                output = output,
                manifestText = withAudio.packageText,
                audio = listOf(declared.entryName!! to "not the hashed bytes".toByteArray()),
            )
            output.toByteArray()
        }
        val forged = MigrationPackageVerifier.verify { ByteArrayInputStream(forgedAudio) }
            as? MigrationPackageVerification.Rejected
            ?: throw AssertionError("forged audio bytes were accepted")
        assertTrue("real reason: ${forged.reason}", forged.reason.contains(declared.entryName!!))
        assertTrue("real reason: ${forged.reason}", forged.reason.contains("SHA-256"))
    }

    // ---------------------------------------------------------------------
    // AC3/AC5 — metadata only vs audio, and the T17 recognition seam
    // ---------------------------------------------------------------------

    @Test
    fun `metadata-only mode never opens audio but audio mode records a missing file`() = runBlocking {
        val input = fixture()
        val metadata = ready(assembler(input, ThrowingAudioReader()).assemble(MigrationMediaPolicy.METADATA_ONLY))
        assertEquals("[]", metadata.packageValue.sections.getValue(MigrationSections.AUDIO_FILES))
        assertEquals(0, metadata.packageValue.manifest.dataSummary.audioFiles)
        assertEquals(MigrationMediaPolicy.METADATA_ONLY, metadata.packageValue.manifest.mediaPolicy)
        assertEquals(emptyList<VerifiedAudioEntry>(), verified(metadata.packageText).audioEntries)

        val reader = RecordingAudioReader(input.audioBytes)
        val audio = ready(assembler(input, reader).assemble(MigrationMediaPolicy.WITH_AUDIO))
        assertEquals(MigrationMediaPolicy.WITH_AUDIO, audio.packageValue.manifest.mediaPolicy)
        val records = MigrationAudioExport.decodeSection(audio.packageValue.sections)
        assertEquals(3, records.size)
        assertEquals(3, audio.packageValue.manifest.dataSummary.audioFiles)
        assertEquals(2, records.count { it.status == MigrationAudioExport.INCLUDED })
        val missing = records.single { it.status == MigrationAudioExport.MISSING }
        assertEquals(JA_B_TRACK, missing.trackUuid)
        assertNull(missing.entryName)
        assertNull(missing.sha256)
        assertTrue(missing.reason.orEmpty().contains("relink"))
        assertEquals(2, audio.audio.included.size)
        assertTrue(reader.opens >= 2)
    }

    @Test
    fun `the T17 recognition seam accepts both published shapes and their entries`() = runBlocking {
        val input = fixture()
        val tempDir = temporaryFolder.newFolder("recognition-${System.nanoTime()}")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            listOf(MigrationMediaPolicy.METADATA_ONLY, MigrationMediaPolicy.WITH_AUDIO).forEach { policy ->
                val destination = MemoryDestination()
                val controller = controller(input, tempDir, scope, RecordingAudioReader(input.audioBytes))
                controller.start(policy, destination)
                awaitPhase(controller, MigrationExportPhase.SUCCEEDED)

                val bytes = destination.bytes()
                val manifestText = ByteArrayInputStream(bytes).use(MigrationPackageContainer::readManifest)
                val decoded = MigrationManifestCodec.decode(manifestText) as? MigrationPackageDecode.Valid
                    ?: throw AssertionError("T17 could not decode $policy package: $manifestText")
                assertEquals(policy, decoded.migrationPackage.manifest.mediaPolicy)
                val verification = MigrationPackageVerifier.verify { ByteArrayInputStream(bytes) }
                val checked = verification as? MigrationPackageVerification.Verified
                    ?: throw AssertionError("T17 could not verify $policy package: $verification")
                assertEquals(MigrationSections.ALL, checked.sections.map { it.name })

                if (policy == MigrationMediaPolicy.METADATA_ONLY) {
                    assertEquals(emptyList<String>(), MigrationPackageContainer.listEntryNames(ByteArrayInputStream(bytes)))
                    assertTrue(checked.audioEntries.isEmpty())
                    // A plain JSON package must never claim packed audio.
                    assertEquals("[]", section(decoded, MigrationSections.AUDIO_FILES))
                } else {
                    val entries = MigrationPackageContainer.listEntryNames(ByteArrayInputStream(bytes))
                    assertEquals(MigrationPackageContainer.MANIFEST_ENTRY, entries.first())
                    assertEquals(
                        listOf("audio/$EN_A_TRACK.mp3", "audio/$JA_A_TRACK.mp3"),
                        entries.drop(1),
                    )
                    assertEquals(2, checked.audioEntries.size)
                    assertNotNull(checked.audioEntries.first { it.entryName == "audio/$EN_A_TRACK.mp3" })
                }
            }
            assertEquals("temp files must be cleaned: ${tempDir.listFiles()?.toList()}", 0, tempDir.listFiles()?.size ?: 0)
        } finally {
            scope.cancel()
        }
    }

    // ---------------------------------------------------------------------
    // AC4 — cancellation and failure recovery
    // ---------------------------------------------------------------------

    @Test
    fun `cancelling during audio collection publishes nothing and leaves no temp file`() = runBlocking {
        val input = fixture()
        val tempDir = temporaryFolder.newFolder("cancel-${System.nanoTime()}")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        lateinit var controller: MigrationExportController
        val reader = object : MigrationAudioReader {
            private val opened = HashSet<String>()
            override fun displayName(locator: String): String? = "song.mp3"
            override fun byteSize(locator: String): Long? = input.audioBytes[locator]?.size?.toLong()
            override fun open(locator: String): InputStream? {
                if (locator == AUDIO_JA_A && opened.add(locator)) controller.cancel()
                return input.audioBytes[locator]?.let { ByteArrayInputStream(it) }
            }
        }
        try {
            val destination = MemoryDestination()
            controller = controller(input, tempDir, scope, reader)

            controller.start(MigrationMediaPolicy.WITH_AUDIO, destination)
            awaitPhase(controller, MigrationExportPhase.CANCELLED)

            assertNull(controller.state.value.failure)
            assertEquals(0, destination.openCount)
            assertEquals(0, destination.bytes().size)
            assertEquals("temp files must be cleaned: ${tempDir.listFiles()?.toList()}", 0, tempDir.listFiles()?.size ?: 0)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a failed publish keeps the preview and retries into a recognizable package`() = runBlocking {
        val input = fixture()
        val tempDir = temporaryFolder.newFolder("retry-${System.nanoTime()}")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val destination = MemoryDestination(failuresBeforeSuccess = 1)
            val controller = controller(input, tempDir, scope, RecordingAudioReader(input.audioBytes))

            controller.start(MigrationMediaPolicy.METADATA_ONLY, destination)
            awaitPhase(controller, MigrationExportPhase.FAILED)
            assertTrue(controller.state.value.failure!!.contains("模拟写入失败"))
            assertTrue(controller.state.value.canRetry)
            assertNotNull(controller.state.value.preview)
            assertEquals(0, destination.bytes().size)
            assertEquals("temp files must be cleaned: ${tempDir.listFiles()?.toList()}", 0, tempDir.listFiles()?.size ?: 0)

            controller.retry()
            awaitPhase(controller, MigrationExportPhase.SUCCEEDED)
            assertEquals(2, destination.openCount)
            val bytes = destination.bytes()
            val manifestText = ByteArrayInputStream(bytes).use(MigrationPackageContainer::readManifest)
            val valid = MigrationManifestCodec.decode(manifestText) as? MigrationPackageDecode.Valid
                ?: throw AssertionError("retried package was not recognizable")
            assertEquals(MIGRATION_PACKAGE_FORMAT, valid.migrationPackage.manifest.format)
            assertTrue(
                "retried package must verify: $bytes",
                MigrationPackageVerifier.verify { ByteArrayInputStream(bytes) } is MigrationPackageVerification.Verified,
            )
            assertEquals("temp files must be cleaned: ${tempDir.listFiles()?.toList()}", 0, tempDir.listFiles()?.size ?: 0)
        } finally {
            scope.cancel()
        }
    }

    // ---------------------------------------------------------------------
    // Fixture data and seam helpers
    // ---------------------------------------------------------------------

    private data class Fixture(
        val tracks: MigrationTrackExportSnapshot,
        val lexemes: MigrationLexemeExportSnapshot,
        val review: MigrationReviewExportSnapshot,
        val grammar: MigrationGrammarExportSnapshot,
        val userContent: MigrationUserContentExportSnapshot,
        val audioCandidates: List<ExportedAudioCandidate>,
        val audioBytes: Map<String, ByteArray>,
    )

    private fun fixture(): Fixture {
        val tracks = listOf(
            track(EN_A_TRACK, "Every memory lingers", "en", false, AUDIO_EN_A),
            track(EN_B_TRACK, "Linger Again", "en", false, null),
            track(JA_A_TRACK, "雨が残る", "ja", false, AUDIO_JA_A),
            track(JA_B_TRACK, "風も残って", "ja", false, AUDIO_JA_B),
            track(MIXED_TRACK, "Linger が残る", "en", true, null),
        )
        val lines = listOf(
            line(EN_A_TRACK, EN_LINE_A, "en", 1, EN_TEXT),
            line(EN_B_TRACK, EN_LINE_B, "en", 1, "One more words that linger"),
            line(JA_A_TRACK, JA_LINE_A, "ja", 1, "雨が残る"),
            line(JA_B_TRACK, JA_LINE_B, "ja", 1, "風も残って"),
            line(MIXED_TRACK, MIXED_LINE_EN, "en", 1, "linger"),
            line(MIXED_TRACK, MIXED_LINE_JA, "ja", 2, "残る"),
        )
        val en = ExportedLexeme(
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
        )
        val ja = ExportedLexeme(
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
        )
        val occurrences = listOf(
            occurrence(EN_LEXEME, EN_A_TRACK, EN_LINE_A, EN_TEXT, "linger"),
            occurrence(EN_LEXEME, EN_B_TRACK, EN_LINE_B, "One more words that linger", "linger"),
            occurrence(JA_LEXEME, JA_A_TRACK, JA_LINE_A, "雨が残る", "残る"),
            occurrence(JA_LEXEME, JA_B_TRACK, JA_LINE_B, "風も残って", "残って"),
            occurrence(EN_LEXEME, MIXED_TRACK, MIXED_LINE_EN, "linger", "linger"),
            occurrence(JA_LEXEME, MIXED_TRACK, MIXED_LINE_JA, "残る", "残る"),
        )
        val versions = listOf(EN_A_TRACK, EN_B_TRACK, JA_A_TRACK, JA_B_TRACK, MIXED_TRACK)
            .map { trackUuid ->
                ExportedLyricVersion(
                    trackUuid = trackUuid,
                    versionUuid = trackUuid,
                    displayName = "原有歌词",
                    fileName = null,
                    primaryLanguage = if (trackUuid.startsWith("ja")) "ja" else "en",
                    isMixedLanguage = trackUuid == MIXED_TRACK,
                    splitRule = "LEGACY",
                    separator = null,
                    contentFingerprint = null,
                    createdAt = CREATED_AT,
                    sourceText = null,
                )
            }
        return Fixture(
            tracks = MigrationTrackExportSnapshot(tracks, lines, versions),
            lexemes = MigrationLexemeExportSnapshot(
                listOf(en, ja),
                occurrences,
                listOf(
                    ExportedLanguagePack("en", "2024.10", 1_024L, "fixture-license", "INSTALLED", CREATED_AT),
                    ExportedLanguagePack("ja", "2024.10", 2_048L, "fixture-license", "INSTALLED", CREATED_AT),
                ),
            ),
            review = MigrationReviewExportSnapshot(
                states = listOf(
                    ExportedReviewState(EN_LEXEME, "KNOW", REVIEWED_AT, DUE_AT, 2, REVIEWED_AT),
                    ExportedReviewState(JA_LEXEME, "FUZZY", REVIEWED_AT, DUE_AT, 1, REVIEWED_AT),
                ),
                events = listOf(
                    ExportedReviewEvent(EN_LEXEME, "event-en-1", "FUZZY", "KNOW", true, true, REVIEWED_AT, 1_200L, "v1"),
                    ExportedReviewEvent(JA_LEXEME, "event-ja-1", "FORGET", "FUZZY", true, false, REVIEWED_AT, null, "legacy"),
                ),
            ),
            grammar = MigrationGrammarExportSnapshot(
                listOf(
                    pack(EN_A_TRACK, EN_LINE_A, "tense", "linger", "lyrics-$EN_A_TRACK", GrammarPackState.READY),
                    pack(EN_B_TRACK, EN_LINE_B, "collocation", "linger", "wrong-fingerprint", GrammarPackState.STALE),
                    pack(JA_A_TRACK, JA_LINE_A, "particle", "残らない", "lyrics-$JA_A_TRACK", GrammarPackState.READY),
                    pack(JA_B_TRACK, JA_LINE_B, "conjugation", "残って", "old-lyrics-$JA_B_TRACK", GrammarPackState.STALE),
                ),
            ),
            userContent = MigrationUserContentExportSnapshot(
                listOf(
                    ExportedUserContent(
                        externalUuid = EN_LEXEME,
                        note = "分享给两首英文歌",
                        familiarity = Familiarity.LEARNING.storageKey,
                        hidden = false,
                        tags = listOf("grammar", "review"),
                        overrides = listOf(
                            ExportedUserOverride(UserOverrideField.MEANING.storageKey, "逗留", UPDATED_AT),
                        ),
                        updatedAt = UPDATED_AT,
                    ),
                    ExportedUserContent(
                        externalUuid = JA_LEXEME,
                        note = null,
                        familiarity = Familiarity.KNOWN.storageKey,
                        hidden = true,
                        tags = emptyList(),
                        overrides = emptyList(),
                        updatedAt = UPDATED_AT,
                    ),
                ),
            ),
            audioCandidates = listOf(
                candidate(EN_A_TRACK, AUDIO_EN_A),
                candidate(JA_A_TRACK, AUDIO_JA_A),
                candidate(JA_B_TRACK, AUDIO_JA_B),
            ),
            audioBytes = mapOf(
                AUDIO_EN_A to "english audio".toByteArray(Charsets.UTF_8),
                AUDIO_JA_A to "japanese audio".toByteArray(Charsets.UTF_8),
            ),
        )
    }

    private fun track(
        uuid: String,
        title: String,
        language: String?,
        mixed: Boolean,
        locator: String?,
    ) = ExportedTrack(
        externalUuid = uuid,
        title = title,
        artist = "Fixture Artist",
        durationMs = 120_000L,
        primaryLanguage = language,
        isMixedLanguage = mixed,
        sourceFingerprint = "fp-$uuid",
        createdAt = CREATED_AT,
        mediaSources = locator?.let { value ->
            listOf(
                ExportedMediaSource(
                    sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                    locator = MigrationTrackExport.exportedLocator(value),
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

    private fun pack(
        trackUuid: String,
        lineKey: String,
        type: String,
        quote: String,
        fingerprint: String,
        state: GrammarPackState,
    ): ExportedGrammarPack {
        val point = ExportedGrammarPoint(
            type = type,
            quote = quote,
            explanation = "关于 $quote 的语法说明",
            order = 1,
            pointKey = grammarPointKey(lineKey, type, quote, 1),
        )
        return ExportedGrammarPack(
            metadata = ExportedGrammarPackMetadata(
                trackExternalUuid = trackUuid,
                schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
                source = GRAMMAR_PACK_SOURCE_EXTERNAL_LLM,
                model = "fixture-model",
                promptVersion = "fixture-prompt-v1",
                explanationLanguage = "zh",
                lyricsFingerprint = fingerprint,
                trackFingerprint = "fp-$trackUuid",
                primaryLanguage = if (trackUuid.startsWith("ja")) "ja" else "en",
                batchIndex = 1,
                batchTotal = 1,
                packGeneratedAt = CREATED_AT,
                importedAt = UPDATED_AT,
            ),
            lines = listOf(
                ExportedGrammarLine(lineKey, 1, quote, "echo-hash", null, listOf(point)),
            ),
            hiddenPointKeys = emptyList(),
            stateAtExport = state.name,
        )
    }

    private fun candidate(trackUuid: String, locator: String) = ExportedAudioCandidate(
        trackExternalUuid = trackUuid,
        sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
        locator = locator,
        healthState = "HEALTHY",
        permissionState = "persisted",
    )

    private fun packager(input: Fixture, reader: MigrationAudioReader) = MigrationAudioPackager(
        source = object : MigrationAudioExportSource {
            override suspend fun candidates() = input.audioCandidates
        },
        reader = reader,
    )

    private fun assembler(
        input: Fixture,
        reader: MigrationAudioReader = RecordingAudioReader(input.audioBytes),
    ): MigrationPackageAssembler = assembler(input, packager(input, reader))

    private fun assembler(input: Fixture, audio: MigrationAudioPackager) = MigrationPackageAssembler(
        tracks = object : MigrationTrackExportSource {
            override suspend fun snapshot() = input.tracks
        },
        lexemes = object : MigrationLexemeExportSource {
            override suspend fun snapshot() = input.lexemes
        },
        userContent = object : MigrationUserContentExportSource {
            override suspend fun snapshot() = input.userContent
        },
        review = object : MigrationReviewExportSource {
            override suspend fun snapshot() = input.review
        },
        grammar = object : MigrationGrammarExportSource {
            override suspend fun snapshot() = input.grammar
        },
        audio = audio,
        appIdentity = MigrationAppIdentity(APP_VERSION_NAME, APP_VERSION_CODE),
        now = { EXPORTED_AT },
    )

    private fun controller(
        input: Fixture,
        tempDir: java.io.File,
        scope: CoroutineScope,
        reader: MigrationAudioReader,
    ): MigrationExportController {
        val audio = packager(input, reader)
        return MigrationExportController(assembler(input, audio), audio, tempDir, scope)
    }

    private suspend fun awaitPhase(controller: MigrationExportController, phase: MigrationExportPhase) =
        withTimeout(5_000) {
            while (controller.state.value.phase != phase) delay(5)
        }

    private fun ready(result: MigrationPackageAssemblyResult): MigrationPackageAssembly =
        (result as? MigrationPackageAssemblyResult.Ready
            ?: throw AssertionError("expected Ready, got $result")).assembly

    private fun verified(text: String): MigrationPackageVerification.Verified =
        (MigrationPackageVerifier.verify(text) as? MigrationPackageVerification.Verified
            ?: throw AssertionError("package did not verify: $text"))

    private fun section(packageText: String, name: String): String =
        section((MigrationManifestCodec.decode(packageText) as MigrationPackageDecode.Valid).migrationPackage, name)

    private fun section(decoded: MigrationPackageDecode.Valid, name: String): String =
        section(decoded.migrationPackage, name)

    private fun section(packageValue: MigrationPackage, name: String): String =
        packageValue.sections.getValue(name)

    private class ThrowingAudioReader : MigrationAudioReader {
        override fun displayName(locator: String): String? =
            throw AssertionError("metadata-only export must not ask for a file name")

        override fun byteSize(locator: String): Long? =
            throw AssertionError("metadata-only export must not ask for a file size")

        override fun open(locator: String): InputStream? =
            throw AssertionError("metadata-only export must not open audio")
    }

    private class RecordingAudioReader(
        private val files: Map<String, ByteArray>,
    ) : MigrationAudioReader {
        var opens: Int = 0
            private set

        override fun displayName(locator: String): String? = if (locator in files) "song.mp3" else null

        override fun byteSize(locator: String): Long? = files[locator]?.size?.toLong()

        override fun open(locator: String): InputStream? {
            opens++
            return files[locator]?.let { ByteArrayInputStream(it) }
        }
    }

    private class MemoryDestination(
        private val failuresBeforeSuccess: Int = 0,
    ) : MigrationExportDestination {
        private val output = ByteArrayOutputStream()
        var openCount: Int = 0
            private set

        override fun openOutput(): OutputStream {
            openCount++
            if (openCount <= failuresBeforeSuccess) throw IOException("模拟写入失败")
            return object : FilterOutputStream(output) {}
        }

        override fun delete() {
            output.reset()
        }

        fun bytes(): ByteArray = output.toByteArray()
    }

    private companion object {
        const val APP_VERSION_NAME = "1.10.0-contract"
        const val APP_VERSION_CODE = 1_100L
        const val EXPORTED_AT = 1_700_009_000_000L
        const val CREATED_AT = 1_700_000_000_000L
        const val REVIEWED_AT = 1_700_000_100_000L
        const val DUE_AT = 1_700_086_400_000L
        const val UPDATED_AT = 1_700_000_200_000L

        const val EN_A_TRACK = "track-en-a"
        const val EN_B_TRACK = "track-en-b"
        const val JA_A_TRACK = "track-ja-a"
        const val JA_B_TRACK = "track-ja-b"
        const val MIXED_TRACK = "track-mixed"
        const val EN_LEXEME = "lexeme-linger"
        const val JA_LEXEME = "lexeme-nokoru"

        const val EN_TEXT = "Every memory seems to linger"
        val EN_LINE_A = "en|Every memory seems to linger|1"
        val EN_LINE_B = "en|One more words that linger|1"
        val JA_LINE_A = "ja|雨が残る|1"
        val JA_LINE_B = "ja|風も残って|1"
        val MIXED_LINE_EN = "en|linger|1"
        val MIXED_LINE_JA = "ja|残る|2"

        const val AUDIO_EN_A = "content://fixture/audio/en-a"
        const val AUDIO_JA_A = "content://fixture/audio/ja-a"
        const val AUDIO_JA_B = "content://fixture/audio/ja-b"
    }
}
