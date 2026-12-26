package com.lyricautopsy.app.migration

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.GRAMMAR_PACK_SOURCE_EXTERNAL_LLM
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.grammarPointKey
import com.lyricautopsy.app.grammar.GRAMMAR_PACK_SCHEMA_VERSION
import com.lyricautopsy.app.grammar.GrammarPackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.File

/**
 * T16.10 on the Android runtime — the bytes produced by the export service
 * must be acceptable to the exact decode/Manifest/container seam T17 consumes.
 *
 * The fixtures are simple and entirely in memory: this is a contract check on
 * real-room-free Android I/O (UTF-8, ZIP, SHA-256, coroutines), not a new
 * import/merge implementation. No network, account, cloud or remote media.
 */
@RunWith(AndroidJUnit4::class)
class MigrationPackageExportDeviceContractTest {
    private val input = deviceFixture()

    @Test
    fun plainJsonPackageIsRecognizedOnAndroid() = runBlocking {
        withController { controller, destination, tempDir ->
            controller.start(MigrationMediaPolicy.METADATA_ONLY, destination)
            awaitPhase(controller, MigrationExportPhase.SUCCEEDED)

            val bytes = destination.bytes()
            val manifestText = ByteArrayInputStream(bytes).use(MigrationPackageContainer::readManifest)
            val decoded = MigrationManifestCodec.decode(manifestText) as? MigrationPackageDecode.Valid
                ?: throw AssertionError("T17 could not decode metadata-only package on device")
            assertEquals(MIGRATION_PACKAGE_FORMAT, decoded.migrationPackage.manifest.format)
            assertEquals(MIGRATION_PACKAGE_SCHEMA_VERSION, decoded.migrationPackage.manifest.schemaVersion)
            assertEquals(MigrationMediaPolicy.METADATA_ONLY, decoded.migrationPackage.manifest.mediaPolicy)
            assertEquals("[]", decoded.migrationPackage.sections.getValue(MigrationSections.AUDIO_FILES))
            assertEquals(emptyList<String>(), MigrationPackageContainer.listEntryNames(ByteArrayInputStream(bytes)))
            val verified = MigrationPackageVerifier.verify { ByteArrayInputStream(bytes) }
                as? MigrationPackageVerification.Verified
                ?: throw AssertionError("T17 could not verify metadata-only package on device")
            assertEquals(MigrationSections.ALL, verified.sections.map { it.name })
            assertTrue(verified.audioEntries.isEmpty())
            assertTempEmpty(tempDir)
        }
    }

    @Test
    fun zipPackageWithMissingAudioIsRecognizedOnAndroid() = runBlocking {
        withController { controller, destination, tempDir ->
            controller.start(MigrationMediaPolicy.WITH_AUDIO, destination)
            awaitPhase(controller, MigrationExportPhase.SUCCEEDED)

            val bytes = destination.bytes()
            val manifestText = ByteArrayInputStream(bytes).use(MigrationPackageContainer::readManifest)
            val decoded = MigrationManifestCodec.decode(manifestText) as? MigrationPackageDecode.Valid
                ?: throw AssertionError("T17 could not decode audio package on device")
            assertEquals(MigrationMediaPolicy.WITH_AUDIO, decoded.migrationPackage.manifest.mediaPolicy)

            val records = MigrationAudioExport.decodeSection(decoded.migrationPackage.sections)
            assertEquals(2, records.size)
            assertEquals(1, records.count { it.status == MigrationAudioExport.INCLUDED })
            val missing = records.single { it.status == MigrationAudioExport.MISSING }
            assertEquals(TRACK_B, missing.trackUuid)
            assertNotNull(missing.reason)

            val entries = MigrationPackageContainer.listEntryNames(ByteArrayInputStream(bytes))
            assertEquals(MigrationPackageContainer.MANIFEST_ENTRY, entries.first())
            assertEquals(listOf("audio/$TRACK_A.mp3"), entries.drop(1))
            val verified = MigrationPackageVerifier.verify { ByteArrayInputStream(bytes) }
                as? MigrationPackageVerification.Verified
                ?: throw AssertionError("T17 could not verify audio package on device")
            assertEquals(1, verified.audioEntries.size)
            assertEquals("audio/$TRACK_A.mp3", verified.audioEntries.single().entryName)
            assertTempEmpty(tempDir)
        }
    }

    @Test
    fun emptyAndIncompatibleFixturesAreRefusedOnAndroid() = runBlocking {
        val empty = input.copy(
            tracks = MigrationTrackExportSnapshot(emptyList(), emptyList()),
            lexemes = MigrationLexemeExportSnapshot(emptyList(), emptyList(), emptyList()),
            review = MigrationReviewExportSnapshot(emptyList(), emptyList()),
            grammar = MigrationGrammarExportSnapshot(emptyList()),
            userContent = MigrationUserContentExportSnapshot(emptyList()),
            audioCandidates = emptyList(),
            audioBytes = emptyMap(),
        )
        val emptyResult = assembler(empty).assemble(MigrationMediaPolicy.METADATA_ONLY)
        val emptyReason = (emptyResult as? MigrationPackageAssemblyResult.Rejected
            ?: throw AssertionError("empty library was accepted on device: $emptyResult")).reason
        assertTrue("real reason: $emptyReason", emptyReason.contains("空"))

        val assembly = ready(assembler(input).assemble(MigrationMediaPolicy.METADATA_ONLY))
        val incompatible = MigrationPackageVerifier.verify(
            assembly.packageText.replaceFirst(
                Regex("\"schemaVersion\":\\d+"),
                "\"schemaVersion\":99",
            ),
        ) as? MigrationPackageVerification.Rejected
            ?: throw AssertionError("incompatible schema was accepted on device")
        assertTrue("real reason: ${incompatible.reason}", incompatible.reason.contains("schemaVersion"))
    }

    private suspend fun withController(block: suspend (MigrationExportController, MemoryDestination, File) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tempDir = File(context.cacheDir, "migration-contract-${System.nanoTime()}")
        assertTrue(tempDir.mkdirs())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            block(controller(tempDir, scope), MemoryDestination(), tempDir)
        } finally {
            scope.cancel()
            tempDir.deleteRecursively()
        }
    }

    private suspend fun awaitPhase(controller: MigrationExportController, phase: MigrationExportPhase) =
        withTimeout(10_000) {
            while (controller.state.value.phase != phase) delay(5)
        }

    private fun assertTempEmpty(tempDir: File) =
        assertEquals("临时目录不得残留半成品：${tempDir.listFiles()?.toList()}", 0, tempDir.listFiles()?.size ?: 0)

    private data class Fixture(
        val tracks: MigrationTrackExportSnapshot,
        val lexemes: MigrationLexemeExportSnapshot,
        val review: MigrationReviewExportSnapshot,
        val grammar: MigrationGrammarExportSnapshot,
        val userContent: MigrationUserContentExportSnapshot,
        val audioCandidates: List<ExportedAudioCandidate>,
        val audioBytes: Map<String, ByteArray>,
    )

    private fun deviceFixture(): Fixture {
        val source = ExportedMediaSource(
            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
            locator = MigrationTrackExport.exportedLocator(AUDIO_A),
            healthState = "HEALTHY",
            permissionState = "persisted",
            permissionDetail = null,
            createdAt = NOW,
        )
        val tracks = listOf(
            ExportedTrack(
                externalUuid = TRACK_A,
                title = "Linger",
                artist = "Device Fixture",
                durationMs = 90_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "fp-$TRACK_A",
                createdAt = NOW,
                mediaSources = listOf(source),
            ),
            ExportedTrack(
                externalUuid = TRACK_B,
                title = "Still",
                artist = "Device Fixture",
                durationMs = 90_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "fp-$TRACK_B",
                createdAt = NOW,
                mediaSources = emptyList(),
            ),
        )
        val lineKey = "en|linger|1"
        val line = ExportedLyricLine(
            trackUuid = TRACK_A,
            lineKey = lineKey,
            language = "en",
            lineOrder = 1,
            rawText = "[00:01.00]linger",
            rawStartTimeMs = 1_000L,
            rawEndTimeMs = null,
            rawLineNumber = 1,
            normalizedText = "linger",
            startTimeMs = 1_000L,
            endTimeMs = 3_000L,
            timingSource = "DERIVED",
            validityState = "VALID",
            inlineTimingMs = null,
        )
        val lexeme = ExportedLexeme(
            externalUuid = LEXEME,
            language = "en",
            normalizedForm = "linger",
            displayForm = "linger",
            partOfSpeech = "verb",
            ipa = null,
            reading = null,
            baseMeaning = "停留",
            meaningSource = "DICTIONARY",
            createdAt = NOW,
        )
        val point = ExportedGrammarPoint(
            type = "tense",
            quote = "linger",
            explanation = "device fixture",
            order = 1,
            pointKey = grammarPointKey(lineKey, "tense", "linger", 1),
        )
        return Fixture(
            tracks = MigrationTrackExportSnapshot(
                tracks,
                listOf(line),
                listOf(TRACK_A, TRACK_B).map { uuid ->
                    ExportedLyricVersion(
                        trackUuid = uuid,
                        versionUuid = uuid,
                        displayName = "原有歌词",
                        fileName = null,
                        primaryLanguage = "en",
                        isMixedLanguage = false,
                        splitRule = "LEGACY",
                        separator = null,
                        contentFingerprint = null,
                        createdAt = NOW,
                        sourceText = null,
                    )
                },
            ),
            lexemes = MigrationLexemeExportSnapshot(
                listOf(lexeme),
                listOf(
                    ExportedOccurrence(
                        lexemeUuid = LEXEME,
                        trackUuid = TRACK_A,
                        lineKey = lineKey,
                        language = "en",
                        surface = "linger",
                        utf16Start = 0,
                        utf16End = 6,
                        contextualMeaning = null,
                        provenance = null,
                        createdAt = NOW,
                    ),
                ),
                listOf(
                    ExportedLanguagePack("en", "2024.10", 1_024L, "fixture", "INSTALLED", NOW),
                ),
            ),
            review = MigrationReviewExportSnapshot(
                listOf(ExportedReviewState(LEXEME, "KNOW", REVIEWED_AT, DUE_AT, 1, REVIEWED_AT)),
                listOf(
                    ExportedReviewEvent(
                        LEXEME, "event-device-1", "FUZZY", "KNOW", true, false,
                        REVIEWED_AT, 500L, "v1",
                    ),
                ),
            ),
            grammar = MigrationGrammarExportSnapshot(
                listOf(
                    ExportedGrammarPack(
                        metadata = ExportedGrammarPackMetadata(
                            trackExternalUuid = TRACK_A,
                            schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
                            source = GRAMMAR_PACK_SOURCE_EXTERNAL_LLM,
                            model = "device-fixture",
                            promptVersion = "v1",
                            explanationLanguage = "zh",
                            lyricsFingerprint = "lyrics-$TRACK_A",
                            trackFingerprint = "fp-$TRACK_A",
                            primaryLanguage = "en",
                            batchIndex = 1,
                            batchTotal = 1,
                            packGeneratedAt = NOW,
                            importedAt = REVIEWED_AT,
                        ),
                        lines = listOf(
                            ExportedGrammarLine(lineKey, 1, "linger", null, "en", listOf(point)),
                        ),
                        hiddenPointKeys = emptyList(),
                        stateAtExport = GrammarPackState.READY.name,
                    ),
                ),
            ),
            userContent = MigrationUserContentExportSnapshot(
                listOf(
                    ExportedUserContent(
                        externalUuid = LEXEME,
                        note = "device fixture",
                        familiarity = Familiarity.LEARNING.storageKey,
                        hidden = false,
                        tags = listOf("fixture"),
                        overrides = emptyList(),
                        updatedAt = REVIEWED_AT,
                    ),
                ),
            ),
            audioCandidates = listOf(
                ExportedAudioCandidate(TRACK_A, MediaSourceKind.LOCAL_FILE.storageKey, AUDIO_A, "HEALTHY", "persisted"),
                ExportedAudioCandidate(TRACK_B, MediaSourceKind.LOCAL_FILE.storageKey, AUDIO_B, "HEALTHY", "persisted"),
            ),
            audioBytes = mapOf(AUDIO_A to "device audio".toByteArray(Charsets.UTF_8)),
        )
    }

    private fun assembler(input: Fixture): MigrationPackageAssembler = MigrationPackageAssembler(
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
        audio = MigrationAudioPackager(
            source = object : MigrationAudioExportSource {
                override suspend fun candidates() = input.audioCandidates
            },
            reader = object : MigrationAudioReader {
                override fun displayName(locator: String): String? = null
                override fun byteSize(locator: String): Long? = null
                override fun open(locator: String): InputStream? = null
            },
        ),
        appIdentity = MigrationAppIdentity("1.10.0-device-contract", 1_100L),
        now = { EXPORTED_AT },
    )

    private fun assembler(input: Fixture, audio: MigrationAudioPackager): MigrationPackageAssembler =
        MigrationPackageAssembler(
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
            appIdentity = MigrationAppIdentity("1.10.0-device-contract", 1_100L),
            now = { EXPORTED_AT },
        )

    private fun controller(tempDir: File, scope: CoroutineScope): MigrationExportController {
        val audio = MigrationAudioPackager(
            source = object : MigrationAudioExportSource {
                override suspend fun candidates() = input.audioCandidates
            },
            reader = object : MigrationAudioReader {
                override fun displayName(locator: String): String? =
                    if (locator == AUDIO_A) "song.mp3" else null

                override fun byteSize(locator: String): Long? =
                    input.audioBytes[locator]?.size?.toLong()

                override fun open(locator: String): InputStream? =
                    input.audioBytes[locator]?.let { ByteArrayInputStream(it) }
            },
        )
        return MigrationExportController(assembler(input, audio), audio, tempDir, scope)
    }

    private fun ready(result: MigrationPackageAssemblyResult): MigrationPackageAssembly =
        (result as? MigrationPackageAssemblyResult.Ready
            ?: throw AssertionError("expected Ready, got $result")).assembly

    private class MemoryDestination : MigrationExportDestination {
        private val output = ByteArrayOutputStream()
        override fun openOutput(): OutputStream = object : FilterOutputStream(output) {}
        override fun delete() {
            output.reset()
        }

        fun bytes(): ByteArray = output.toByteArray()
    }

    private companion object {
        const val TRACK_A = "device-track-a"
        const val TRACK_B = "device-track-b"
        const val LEXEME = "device-lexeme-linger"
        const val AUDIO_A = "content://device/audio/a"
        const val AUDIO_B = "content://device/audio/b"
        const val NOW = 1_700_000_000_000L
        const val REVIEWED_AT = 1_700_000_100_000L
        const val DUE_AT = 1_700_086_400_000L
        const val EXPORTED_AT = 1_700_009_000_000L
    }
}
