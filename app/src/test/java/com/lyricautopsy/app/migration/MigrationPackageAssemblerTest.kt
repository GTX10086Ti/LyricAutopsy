package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.MediaSourceKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest

/**
 * T16.8 — complete package assembly: every section, checksum, version and the
 * provenance a reader identifies before importing.
 *
 * Pure Kotlin: the six export seams are fakes, so the test states exactly what
 * the assembler is allowed to read and proves that the finished document is the
 * one T16.1's Manifest contract accepts.
 */
class MigrationPackageAssemblerTest {
    // -----------------------------------------------------------------
    // AC1 — every data section is present and individually verifiable
    // -----------------------------------------------------------------

    @Test
    fun `every canonical section is written and carries its own checksum`() = runBlocking {
        val assembly = ready(assembler().assemble(MigrationMediaPolicy.METADATA_ONLY))

        val packageValue = assembly.packageValue
        assertEquals(MigrationSections.ALL, packageValue.sections.keys.toList())
        assertEquals(packageValue.sections.keys, packageValue.manifest.checksums.keys)
        assertTrue(
            MigrationChecksums.verify(
                packageValue.sections,
                packageValue.manifest.checksums,
            ).isEmpty(),
        )
        packageValue.sections.forEach { (section, text) ->
            assertEquals(
                "数据段 $section 的校验和必须覆盖其完整文本",
                MigrationChecksums.sha256(text),
                packageValue.manifest.checksums.getValue(section),
            )
        }

        // The document survives the Manifest contract unchanged.
        val decoded = MigrationManifestCodec.decode(assembly.packageText)
            as? MigrationPackageDecode.Valid
            ?: throw AssertionError("expected valid package, got ${assembly.packageText}")
        assertEquals(packageValue.sections, decoded.migrationPackage.sections)
        assertEquals(1, packageValue.manifest.dataSummary.lexemes)
        assertEquals(0, packageValue.manifest.dataSummary.tracks)
    }

    @Test
    fun `the verifier reports every section with its count and digest`() = runBlocking {
        val assembly = ready(assembler().assemble(MigrationMediaPolicy.METADATA_ONLY))

        val verification = MigrationPackageVerifier.verify(assembly.packageText)
        val checked = verification as? MigrationPackageVerification.Verified
            ?: throw AssertionError("expected Verified, got $verification")
        assertEquals(MigrationSections.ALL, checked.sections.map { it.name })
        checked.sections.forEach { section ->
            assertEquals(
                assembly.packageValue.manifest.checksums.getValue(section.name),
                section.sha256,
            )
            assertEquals(
                assembly.packageValue.manifest.dataSummary.countFor(section.name),
                section.entryCount,
            )
        }
        assertEquals(emptyList<VerifiedAudioEntry>(), verification.audioEntries)
    }

    // -----------------------------------------------------------------
    // AC2 — schema version and exporting app version are identifiable
    // -----------------------------------------------------------------

    @Test
    fun `schema version export time and exporting app version are recorded`() = runBlocking {
        val assembly = ready(assembler().assemble(MigrationMediaPolicy.METADATA_ONLY))
        val manifest = assembly.packageValue.manifest

        assertEquals(MIGRATION_PACKAGE_FORMAT, manifest.format)
        assertEquals(MIGRATION_PACKAGE_SCHEMA_VERSION, manifest.schemaVersion)
        assertEquals(EXPORTED_AT, manifest.exportedAt)
        assertEquals(APP_VERSION_NAME, manifest.appVersionName)
        assertEquals(APP_VERSION_CODE, manifest.appVersionCode)
        assertEquals(MigrationMediaPolicy.METADATA_ONLY, manifest.mediaPolicy)

        val decoded = MigrationManifestCodec.decode(assembly.packageText)
            as? MigrationPackageDecode.Valid
            ?: throw AssertionError("expected valid package, got $assembly")
        assertEquals(MIGRATION_PACKAGE_SCHEMA_VERSION, decoded.migrationPackage.manifest.schemaVersion)
        assertEquals(APP_VERSION_NAME, decoded.migrationPackage.manifest.appVersionName)
        assertEquals(APP_VERSION_CODE, decoded.migrationPackage.manifest.appVersionCode)
    }

    // -----------------------------------------------------------------
    // AC3 — corrupted packages and empty libraries never leave the assembler
    // -----------------------------------------------------------------

    @Test
    fun `an empty library is rejected instead of writing an empty package`() = runBlocking {
        val result = assembler(
            lexemes = MigrationLexemeExportSnapshot(emptyList(), emptyList(), emptyList()),
        ).assemble(MigrationMediaPolicy.METADATA_ONLY)

        val reason = (result as? MigrationPackageAssemblyResult.Rejected
            ?: throw AssertionError("expected rejection, got $result")).reason
        assertTrue("real reason: $reason", reason.contains("空"))
    }

    @Test
    fun `a tampered section is refused by the verifier before import`() = runBlocking {
        val assembly = ready(assembler().assemble(MigrationMediaPolicy.METADATA_ONLY))
        val tampered = assembly.packageText.replace(LEXEME_UUID, "another-lexeme")

        val verification = MigrationPackageVerifier.verify(tampered)
        val reason = (verification as? MigrationPackageVerification.Rejected
            ?: throw AssertionError("expected rejection, got $verification")).reason
        assertTrue("real reason: $reason", reason.contains(MigrationSections.LEXEMES))
        assertTrue("real reason: $reason", reason.contains("校验和"))
    }

    // -----------------------------------------------------------------
    // Metadata-only and audio-inclusive modes
    // -----------------------------------------------------------------

    @Test
    fun `metadata only declares an empty audio section and never opens a source`() = runBlocking {
        val assembly = ready(
            assembler(
                audio = MigrationAudioPackager(
                    source = FakeAudioSource(listOf(candidate())),
                    reader = ThrowingAudioReader,
                ),
            ).assemble(MigrationMediaPolicy.METADATA_ONLY),
        )

        assertEquals("[]", assembly.packageValue.sections.getValue(MigrationSections.AUDIO_FILES))
        assertEquals(0, assembly.packageValue.manifest.dataSummary.audioFiles)
        assertEquals(emptyList<IncludedAudio>(), assembly.audio.included)
        assertEquals(MigrationMediaPolicy.METADATA_ONLY, assembly.packageValue.manifest.mediaPolicy)
    }

    @Test
    fun `audio mode records the copied file and the archive verifies byte for byte`() = runBlocking {
        val bytes = "packed audio bytes".toByteArray(Charsets.UTF_8)
        val packager = MigrationAudioPackager(
            source = FakeAudioSource(listOf(candidate())),
            reader = FakeAudioReader(files = mapOf(LOCATOR to bytes)),
        )
        val assembly = ready(
            assembler(
                tracks = trackSnapshotWithLexeme(),
                audio = packager,
            ).assemble(MigrationMediaPolicy.WITH_AUDIO),
        )

        assertEquals(MigrationMediaPolicy.WITH_AUDIO, assembly.packageValue.manifest.mediaPolicy)
        assertEquals(1, assembly.packageValue.manifest.dataSummary.audioFiles)
        val included = assembly.audio.included.single()
        assertEquals(ENTRY_NAME, included.entryName)
        assertEquals(bytes.size.toLong(), included.byteSize)
        assertEquals(sha256(bytes), included.sha256)

        val zip = ByteArrayOutputStream().use { output ->
            MigrationPackageContainer.write(
                output = output,
                manifestText = assembly.packageText,
                audio = listOf(included.entryName to bytes),
            )
            output.toByteArray()
        }
        val verification = MigrationPackageVerifier.verify { ByteArrayInputStream(zip) }
        val valid = verification as? MigrationPackageVerification.Verified
            ?: throw AssertionError("expected Verified, got $verification")
        assertEquals(1, valid.audioEntries.size)
        assertEquals(ENTRY_NAME, valid.audioEntries.single().entryName)
        assertEquals(sha256(bytes), valid.audioEntries.single().sha256)
        assertEquals(bytes.size.toLong(), valid.audioEntries.single().byteSize)
    }

    @Test
    fun `the same library and clock always produce the same package text`() = runBlocking {
        val first = ready(assembler().assemble(MigrationMediaPolicy.METADATA_ONLY))
        val second = ready(assembler().assemble(MigrationMediaPolicy.METADATA_ONLY))

        assertEquals(first.packageText, second.packageText)
        assertEquals(first.packageValue.manifest.checksums, second.packageValue.manifest.checksums)
        assertFalse(first.packageValue.isEmpty())
    }

    // -----------------------------------------------------------------
    // Fixtures
    // -----------------------------------------------------------------

    private fun assembler(
        lexemes: MigrationLexemeExportSnapshot = snapshotWithLexeme(),
        tracks: MigrationTrackExportSnapshot = MigrationTrackExportSnapshot(emptyList(), emptyList()),
        audio: MigrationAudioPackager = MigrationAudioPackager(
            source = FakeAudioSource(emptyList()),
            reader = ThrowingAudioReader,
        ),
    ): MigrationPackageAssembler = MigrationPackageAssembler(
        tracks = FakeTrackSource(tracks),
        lexemes = FakeLexemeSource(lexemes),
        userContent = FakeUserContentSource(MigrationUserContentExportSnapshot(emptyList())),
        review = FakeReviewSource(MigrationReviewExportSnapshot(emptyList(), emptyList())),
        grammar = FakeGrammarSource(MigrationGrammarExportSnapshot(emptyList())),
        audio = audio,
        appIdentity = MigrationAppIdentity(APP_VERSION_NAME, APP_VERSION_CODE),
        now = { EXPORTED_AT },
    )

    private fun snapshotWithLexeme(): MigrationLexemeExportSnapshot =
        MigrationLexemeExportSnapshot(
            lexemes = listOf(
                ExportedLexeme(
                    externalUuid = LEXEME_UUID,
                    language = "en",
                    normalizedForm = "linger",
                    displayForm = "linger",
                    partOfSpeech = "verb",
                    ipa = null,
                    reading = null,
                    baseMeaning = null,
                    meaningSource = null,
                    createdAt = 1_700_000_000_000L,
                ),
            ),
            occurrences = emptyList(),
            languagePacks = emptyList(),
        )

    private fun ready(result: MigrationPackageAssemblyResult): MigrationPackageAssembly =
        (result as? MigrationPackageAssemblyResult.Ready
            ?: throw AssertionError("expected Ready, got $result")).assembly

    private fun trackSnapshotWithLexeme(): MigrationTrackExportSnapshot =
        MigrationTrackExportSnapshot(
            tracks = listOf(
                ExportedTrack(
                    externalUuid = LEXEME_UUID,
                    title = "Audio fixture",
                    artist = null,
                    durationMs = 60_000L,
                    primaryLanguage = "en",
                    isMixedLanguage = false,
                    sourceFingerprint = "fingerprint-audio",
                    createdAt = 1_700_000_000_000L,
                    mediaSources = emptyList(),
                    activeVersionUuid = LEXEME_UUID,
                    showTranslations = true,
                ),
            ),
            lyricLines = emptyList(),
            lyricVersions = listOf(
                ExportedLyricVersion(
                    trackUuid = LEXEME_UUID,
                    versionUuid = LEXEME_UUID,
                    displayName = "原有歌词",
                    fileName = null,
                    primaryLanguage = "en",
                    isMixedLanguage = false,
                    splitRule = "LEGACY",
                    separator = null,
                    contentFingerprint = null,
                    createdAt = 1_700_000_000_000L,
                    sourceText = null,
                ),
            ),
        )

    private fun candidate() = ExportedAudioCandidate(
        trackExternalUuid = LEXEME_UUID,
        sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
        locator = LOCATOR,
        healthState = "HEALTHY",
        permissionState = "persisted",
    )

    private fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(digest.size * 2) {
            digest.forEach { byte ->
                val value = byte.toInt() and 0xFF
                append(HEX[value ushr 4])
                append(HEX[value and 0x0F])
            }
        }
    }

    private class FakeTrackSource(
        private val value: MigrationTrackExportSnapshot,
    ) : MigrationTrackExportSource {
        override suspend fun snapshot(): MigrationTrackExportSnapshot = value
    }

    private class FakeLexemeSource(
        private val value: MigrationLexemeExportSnapshot,
    ) : MigrationLexemeExportSource {
        override suspend fun snapshot(): MigrationLexemeExportSnapshot = value
    }

    private class FakeUserContentSource(
        private val value: MigrationUserContentExportSnapshot,
    ) : MigrationUserContentExportSource {
        override suspend fun snapshot(): MigrationUserContentExportSnapshot = value
    }

    private class FakeReviewSource(
        private val value: MigrationReviewExportSnapshot,
    ) : MigrationReviewExportSource {
        override suspend fun snapshot(): MigrationReviewExportSnapshot = value
    }

    private class FakeGrammarSource(
        private val value: MigrationGrammarExportSnapshot,
    ) : MigrationGrammarExportSource {
        override suspend fun snapshot(): MigrationGrammarExportSnapshot = value
    }

    private class FakeAudioSource(
        private val value: List<ExportedAudioCandidate>,
    ) : MigrationAudioExportSource {
        override suspend fun candidates(): List<ExportedAudioCandidate> = value
    }

    private object ThrowingAudioReader : MigrationAudioReader {
        override fun displayName(locator: String): String? =
            throw AssertionError("仅元数据导出不得询问音频文件名")

        override fun byteSize(locator: String): Long? =
            throw AssertionError("仅元数据导出不得读取音频大小")

        override fun open(locator: String): InputStream =
            throw AssertionError("仅元数据导出不得打开音频文件")
    }

    private class FakeAudioReader(
        private val files: Map<String, ByteArray>,
    ) : MigrationAudioReader {
        override fun displayName(locator: String): String? = "song.mp3"

        override fun byteSize(locator: String): Long? = files[locator]?.size?.toLong()

        override fun open(locator: String): InputStream? =
            files[locator]?.let { ByteArrayInputStream(it) }
    }

    private companion object {
        const val LEXEME_UUID = "lexeme-stable-uuid"
        const val LOCATOR = "content://media/external/audio/media/1"
        const val ENTRY_NAME = "audio/$LEXEME_UUID.mp3"
        const val APP_VERSION_NAME = "9.9.9-test"
        const val APP_VERSION_CODE = 909L
        const val EXPORTED_AT = 1_700_000_900_000L
        const val HEX = "0123456789abcdef"
    }
}
