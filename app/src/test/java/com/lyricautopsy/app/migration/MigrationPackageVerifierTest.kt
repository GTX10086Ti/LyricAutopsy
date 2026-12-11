package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.MediaSourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * T16.8 — the pre-import gate: checksums, versions, provenance and archive
 * bytes must all agree before a package may be trusted.
 *
 * Pure Kotlin. Archives are produced with the production container, and the
 * "corrupted" cases change exactly one fact (one byte, one missing entry, one
 * extra entry) so every rejection names the real culprit.
 */
class MigrationPackageVerifierTest {
    // -----------------------------------------------------------------
    // AC1 — every data section can be verified
    // -----------------------------------------------------------------

    @Test
    fun `every section is verified with its declared count and recomputed digest`() {
        val text = packageText(sampleSections())

        val verification = verified(MigrationPackageVerifier.verify(text))
        assertEquals(MigrationSections.ALL, verification.sections.map { it.name })
        verification.sections.forEach { section ->
            assertEquals(
                MigrationChecksums.sha256(
                    verification.packageValue.sections.getValue(section.name),
                ),
                section.sha256,
            )
            assertEquals(
                verification.packageValue.manifest.dataSummary.countFor(section.name),
                section.entryCount,
            )
        }
        assertTrue(verification.audioEntries.isEmpty())
    }

    // -----------------------------------------------------------------
    // AC2 — schema version and exporting app version are identifiable
    // -----------------------------------------------------------------

    @Test
    fun `a verified package identifies its schema version and exporting app version`() {
        val verification = verified(MigrationPackageVerifier.verify(packageText(sampleSections())))
        val manifest = verification.packageValue.manifest

        assertEquals(MIGRATION_PACKAGE_FORMAT, manifest.format)
        assertEquals(MIGRATION_PACKAGE_SCHEMA_VERSION, manifest.schemaVersion)
        assertEquals(APP_VERSION_NAME, manifest.appVersionName)
        assertEquals(APP_VERSION_CODE, manifest.appVersionCode)
        assertEquals(EXPORTED_AT, manifest.exportedAt)
    }

    // -----------------------------------------------------------------
    // AC3 — corrupted packages are detected before import
    // -----------------------------------------------------------------

    @Test
    fun `a tampered section is rejected by name`() {
        val tampered = packageText(sampleSections()).replace(TRACK_UUID, "another-track")

        val reason = rejected(MigrationPackageVerifier.verify(tampered))
        assertTrue("real reason: $reason", reason.contains(MigrationSections.TRACKS))
        assertTrue("real reason: $reason", reason.contains("校验和"))
    }

    @Test
    fun `a plain package that claims packed audio is rejected`() {
        val bytes = "audio".toByteArray(Charsets.UTF_8)
        val sections = audioSections(bytes)
        val text = packageText(sections, MigrationMediaPolicy.WITH_AUDIO)

        val reason = rejected(MigrationPackageVerifier.verify(text))
        assertTrue("real reason: $reason", reason.contains("压缩包"))
        assertTrue("real reason: $reason", reason.contains("音频"))

        // The same package object cannot be called verified either: the archive
        // bytes are simply not available.
        val packageValue = (MigrationManifestCodec.decode(text) as MigrationPackageDecode.Valid)
            .migrationPackage
        val objectReason = rejected(MigrationPackageVerifier.verify(packageValue))
        assertTrue("real reason: $objectReason", objectReason.contains("压缩包"))
    }

    @Test
    fun `an audio entry whose bytes changed is rejected by entry name`() {
        val original = "original audio bytes".toByteArray(Charsets.UTF_8)
        val tampered = original.copyOf().also { it[0] = (it[0] + 1).toByte() }
        val text = packageText(audioSections(original), MigrationMediaPolicy.WITH_AUDIO)
        val zip = zipOf(text, ENTRIES_NAME to tampered)

        val reason = rejected(MigrationPackageVerifier.verify { ByteArrayInputStream(zip) })
        assertTrue("real reason: $reason", reason.contains(ENTRIES_NAME))
        assertTrue("real reason: $reason", reason.contains("SHA-256"))
    }

    @Test
    fun `a missing declared audio entry is rejected`() {
        val bytes = "audio".toByteArray(Charsets.UTF_8)
        val text = packageText(audioSections(bytes), MigrationMediaPolicy.WITH_AUDIO)
        val zip = zipOf(text)

        val reason = rejected(MigrationPackageVerifier.verify { ByteArrayInputStream(zip) })
        assertTrue("real reason: $reason", reason.contains("缺少"))
        assertTrue("real reason: $reason", reason.contains(ENTRIES_NAME))
    }

    @Test
    fun `an undeclared archive entry is rejected instead of ignored`() {
        val bytes = "audio".toByteArray(Charsets.UTF_8)
        val text = packageText(audioSections(bytes), MigrationMediaPolicy.WITH_AUDIO)
        val zip = zipOf(
            text,
            ENTRIES_NAME to bytes,
            "audio/smuggled.mp3" to "extra".toByteArray(Charsets.UTF_8),
        )

        val reason = rejected(MigrationPackageVerifier.verify { ByteArrayInputStream(zip) })
        assertTrue("real reason: $reason", reason.contains("未在"))
        assertTrue("real reason: $reason", reason.contains("smuggled.mp3"))
    }

    @Test
    fun `a truncated archive is rejected without throwing`() {
        val bytes = "audio".toByteArray(Charsets.UTF_8)
        val text = packageText(audioSections(bytes), MigrationMediaPolicy.WITH_AUDIO)
        val zip = zipOf(text, ENTRIES_NAME to bytes)
        val truncated = zip.copyOfRange(0, 20)

        val reason = rejected(MigrationPackageVerifier.verify { ByteArrayInputStream(truncated) })
        assertTrue("real reason: $reason", reason.isNotBlank())
    }

    @Test
    fun `a metadata only zip is accepted and a plain package keeps working`() {
        val metadataText = packageText(sampleSections())

        val plain = verified(MigrationPackageVerifier.verify { ByteArrayInputStream(metadataText.toByteArray(Charsets.UTF_8)) })
        assertEquals(MigrationSections.ALL, plain.sections.map { it.name })
        assertTrue(plain.audioEntries.isEmpty())

        val zip = zipOf(metadataText)
        val archived = verified(MigrationPackageVerifier.verify { ByteArrayInputStream(zip) })
        assertEquals(MigrationSections.ALL, archived.sections.map { it.name })
        assertTrue(archived.audioEntries.isEmpty())
    }

    @Test
    fun `a package written before the audio section existed is still verifiable`() {
        val older = linkedMapOf(
            MigrationSections.TRACKS to "[{\"externalUuid\":\"$TRACK_UUID\"}]",
            MigrationSections.LYRIC_LINES to "[]",
        )

        val verification = verified(MigrationPackageVerifier.verify(packageText(older)))
        assertEquals(
            listOf(MigrationSections.TRACKS, MigrationSections.LYRIC_LINES),
            verification.sections.map { it.name },
        )
        assertTrue(verification.audioEntries.isEmpty())
    }

    // -----------------------------------------------------------------
    // Fixtures
    // -----------------------------------------------------------------

    private fun sampleSections(): LinkedHashMap<String, String> =
        LinkedHashMap<String, String>().apply {
            MigrationSections.ALL.forEach { put(it, "[]") }
            put(MigrationSections.TRACKS, "[{\"externalUuid\":\"$TRACK_UUID\"}]")
        }

    private fun audioSections(bytes: ByteArray): LinkedHashMap<String, String> =
        sampleSections().apply {
            put(
                MigrationSections.AUDIO_FILES,
                MigrationAudioExport.encodeAudioFiles(
                    listOf(
                        ExportedAudioFile(
                            trackUuid = TRACK_UUID,
                            sourceLocator = MigrationTrackExport.exportedLocator(LOCATOR),
                            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                            originalFileName = "song.mp3",
                            entryName = ENTRIES_NAME,
                            byteSize = bytes.size.toLong(),
                            sha256 = sha256(bytes),
                            status = MigrationAudioExport.INCLUDED,
                            reason = null,
                        ),
                    ),
                ),
            )
        }

    private fun packageText(
        sections: Map<String, String>,
        mediaPolicy: MigrationMediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
    ): String {
        val result = MigrationManifestCodec.encode(
            MigrationPackage(
                manifest = MigrationManifest(
                    exportedAt = EXPORTED_AT,
                    appVersionName = APP_VERSION_NAME,
                    appVersionCode = APP_VERSION_CODE,
                    checksums = MigrationChecksums.compute(sections),
                    dataSummary = MigrationDataSummary.fromSections(sections)!!,
                    mediaPolicy = mediaPolicy,
                ),
                sections = sections,
            ),
        )
        return (result as? MigrationPackageEncode.Valid
            ?: throw AssertionError("expected encode success, got $result")).text
    }

    private fun zipOf(manifestText: String, vararg entries: Pair<String, ByteArray>): ByteArray =
        ByteArrayOutputStream().use { output ->
            MigrationPackageContainer.write(
                output = output,
                manifestText = manifestText,
                audio = entries.toList(),
            )
            output.toByteArray()
        }

    private fun verified(
        result: MigrationPackageVerification,
    ): MigrationPackageVerification.Verified = result as? MigrationPackageVerification.Verified
        ?: throw AssertionError("expected Verified, got $result")

    private fun rejected(result: MigrationPackageVerification): String =
        (result as? MigrationPackageVerification.Rejected
            ?: throw AssertionError("expected Rejected, got $result")).reason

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

    private companion object {
        const val TRACK_UUID = "track-stable-uuid"
        const val LOCATOR = "content://media/external/audio/media/1"
        const val ENTRIES_NAME = "audio/$TRACK_UUID.mp3"
        const val APP_VERSION_NAME = "9.9.9-test"
        const val APP_VERSION_CODE = 909L
        const val EXPORTED_AT = 1_700_000_900_000L
        const val HEX = "0123456789abcdef"
    }
}
