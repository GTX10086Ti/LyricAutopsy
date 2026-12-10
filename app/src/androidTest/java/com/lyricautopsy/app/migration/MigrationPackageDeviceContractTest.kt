package com.lyricautopsy.app.migration

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T16.1 — the same Manifest contract on the Android runtime.
 *
 * No network, account or audio is involved: this only proves that the pure
 * Kotlin JSON codec, SHA-256 implementation and rejection reasons behave the
 * same on-device as they do in the JVM unit tests.
 */
@RunWith(AndroidJUnit4::class)
class MigrationPackageDeviceContractTest {
    @Test
    fun encodeDecodeAndVerifyRoundTripOnAndroid() {
        val sections = sampleSections()
        val text = encode(sections)

        val valid = validDecode(text)
        assertEquals(MIGRATION_PACKAGE_FORMAT, valid.migrationPackage.manifest.format)
        assertEquals(MIGRATION_PACKAGE_SCHEMA_VERSION, valid.migrationPackage.manifest.schemaVersion)
        assertEquals(APP_VERSION_NAME, valid.migrationPackage.manifest.appVersionName)
        assertEquals(APP_VERSION_CODE, valid.migrationPackage.manifest.appVersionCode)
        assertEquals(sections.keys, valid.migrationPackage.manifest.checksums.keys)
        assertTrue(MigrationChecksums.verify(sections, valid.migrationPackage.manifest.checksums).isEmpty())
        assertEquals(1, valid.migrationPackage.manifest.dataSummary.tracks)
    }

    @Test
    fun aTamperedSectionIsRejectedByNameOnAndroid() {
        val text = encode(sampleSections())
        // Only the section text contains "t1"; the checksums and every other
        // field stay byte-for-byte identical, so this is a real tamper test.
        val tamperedText = text.replace("t1", "tampered")

        val reason = rejection(tamperedText)
        assertTrue("real reason: $reason", reason.contains(MigrationSections.TRACKS))
        assertTrue("real reason: $reason", reason.contains("校验和"))
    }

    @Test
    fun aSummaryCountMismatchIsRejectedOnAndroid() {
        val text = encode(sampleSections())

        val reason = rejection(text.replace("\"tracks\":1", "\"tracks\":2"))
        assertTrue("real reason: $reason", reason.contains(MigrationSections.TRACKS))
        assertTrue("real reason: $reason", reason.contains("摘要计数"))
    }

    @Test
    fun anEmptyPackageIsRejectedOnAndroid() {
        val emptySections = linkedMapOf<String, String>()
        val emptyPackage = MigrationPackage(
            manifest = MigrationManifest(
                exportedAt = EXPORTED_AT,
                appVersionName = APP_VERSION_NAME,
                appVersionCode = APP_VERSION_CODE,
                checksums = MigrationChecksums.compute(emptySections),
                dataSummary = MigrationDataSummary.fromSections(emptySections)!!,
                mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
            ),
            sections = emptySections,
        )

        val encodeResult = MigrationManifestCodec.encode(emptyPackage)
        val encodeReason = (encodeResult as? MigrationPackageEncode.Rejected
            ?: throw AssertionError("expected encode rejection, got $encodeResult")).reason
        assertTrue("real reason: $encodeReason", encodeReason.contains("空"))

        val decodeReason = rejection(EMPTY_DOCUMENT)
        assertTrue("real reason: $decodeReason", decodeReason.contains("空"))

        val whitespaceSections = linkedMapOf(MigrationSections.TRACKS to "[ ]")
        val whitespaceEmptyPackage = MigrationPackage(
            manifest = MigrationManifest(
                exportedAt = EXPORTED_AT,
                appVersionName = APP_VERSION_NAME,
                appVersionCode = APP_VERSION_CODE,
                checksums = MigrationChecksums.compute(whitespaceSections),
                dataSummary = MigrationDataSummary.fromSections(whitespaceSections)!!,
                mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
            ),
            sections = whitespaceSections,
        )
        val whitespaceReason = (
            MigrationManifestCodec.encode(whitespaceEmptyPackage) as? MigrationPackageEncode.Rejected
                ?: throw AssertionError("expected encode rejection for whitespace empty array")
            ).reason
        assertTrue("real reason: $whitespaceReason", whitespaceReason.contains("空"))
    }

    private companion object {
        const val EXPORTED_AT = 1_700_000_000_000L
        const val APP_VERSION_NAME = "1.0"
        const val APP_VERSION_CODE = 1L

        const val EMPTY_DOCUMENT = """
            {"manifest":{"format":"lyricautopsy-migration-package","schemaVersion":1,
            "exportedAt":1700000000000,"appVersionName":"1.0","appVersionCode":1,
            "checksums":{},"dataSummary":{"tracks":0,"lyricLines":0,"lexemes":0,"occurrences":0,
            "reviewStates":0,"reviewEvents":0,"grammarPacks":0,"audioFiles":0,
            "userContent":0,"languagePacks":0},"mediaPolicy":"METADATA_ONLY"},"sections":{}}
        """

        fun sampleSections(): LinkedHashMap<String, String> = linkedMapOf(
            MigrationSections.TRACKS to "[{\"uuid\":\"t1\"}]",
            MigrationSections.LYRIC_LINES to "[{\"lineKey\":\"l1\"}]",
        )

        fun encode(sections: Map<String, String>): String {
            val result = MigrationManifestCodec.encode(
                MigrationPackage(
                    manifest = MigrationManifest(
                        exportedAt = EXPORTED_AT,
                        appVersionName = APP_VERSION_NAME,
                        appVersionCode = APP_VERSION_CODE,
                        checksums = MigrationChecksums.compute(sections),
                        dataSummary = MigrationDataSummary.fromSections(sections)!!,
                        mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
                    ),
                    sections = sections,
                ),
            )
            return (result as? MigrationPackageEncode.Valid
                ?: throw AssertionError("expected encode success, got $result")).text
        }

        fun validDecode(text: String): MigrationPackageDecode.Valid {
            val result = MigrationManifestCodec.decode(text)
            return result as? MigrationPackageDecode.Valid
                ?: throw AssertionError("expected Valid, got $result")
        }

        fun rejection(text: String): String {
            val result = MigrationManifestCodec.decode(text)
            return (result as? MigrationPackageDecode.Rejected
                ?: throw AssertionError("expected rejection, got $result")).reason
        }
    }
}
