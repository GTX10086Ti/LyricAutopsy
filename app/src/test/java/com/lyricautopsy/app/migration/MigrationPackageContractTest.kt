package com.lyricautopsy.app.migration

import com.lyricautopsy.app.migration.MigrationPackageDecode.Rejected
import com.lyricautopsy.app.migration.MigrationPackageDecode.Valid
import com.lyricautopsy.app.migration.MigrationPackageEncode
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T16.1 — the whole local-migration Manifest contract, stated once.
 *
 * The tests below drive the exact encode/decode seam later tickets will use:
 * no database, no Android runtime, no network. Every rejection asserts the
 * learner-facing reason names the field or section that went wrong, so a
 * generic "invalid package" cannot pass by accident.
 */
class MigrationPackageContractTest {
    private val exportedAt = 1_700_000_000_000L
    private val appVersionName = "1.0"
    private val appVersionCode = 1L

    // ---------------------------------------------------------------------
    // AC1 — format, schema version, export time and app version
    // ---------------------------------------------------------------------

    @Test
    fun `encoded document carries format schema version export time and app version`() {
        val sections = sampleSections()
        val text = encode(sections)

        assertTrue(text.contains("\"format\":\"$MIGRATION_PACKAGE_FORMAT\""))
        // schemaVersion is checked exactly below via the decoded manifest; a
        // substring check would falsely match 10, 11, 100 and so on.
        assertTrue(text.contains("\"exportedAt\":$exportedAt"))
        assertTrue(text.contains("\"appVersionName\":\"$appVersionName\""))
        assertTrue(text.contains("\"appVersionCode\":$appVersionCode"))

        val valid = validDecode(text)
        assertEquals(MIGRATION_PACKAGE_FORMAT, valid.migrationPackage.manifest.format)
        assertEquals(MIGRATION_PACKAGE_SCHEMA_VERSION, valid.migrationPackage.manifest.schemaVersion)
        assertEquals(exportedAt, valid.migrationPackage.manifest.exportedAt)
        assertEquals(appVersionName, valid.migrationPackage.manifest.appVersionName)
        assertEquals(appVersionCode, valid.migrationPackage.manifest.appVersionCode)
    }

    @Test
    fun `missing or wrong format is rejected with a Chinese reason`() {
        val missing = rejection(rawDocument(format = Missing))
        val wrong = rejection(rawDocument(format = "lyricautopsy-something-else"))

        assertTrue("real reason: $missing", missing.contains("format") && missing.contains("迁移包"))
        assertTrue("real reason: $wrong", wrong.contains("format") && wrong.contains("迁移包"))
    }

    @Test
    fun `missing wrong or unknown schema version is rejected`() {
        listOf(Missing, 3, 99, "2", "1.0").forEach { value ->
            val reason = rejection(rawDocument(schemaVersion = value!!))
            assertTrue("real reason for $value: $reason", reason.contains("schemaVersion"))
        }
    }

    @Test
    fun `missing wrong or non positive exported at is rejected`() {
        listOf(Missing, "1700000000000", 0, -1).forEach { value ->
            val reason = rejection(rawDocument(exportedAt = value!!))
            assertTrue("real reason for $value: $reason", reason.contains("exportedAt"))
        }
    }

    @Test
    fun `missing wrong or blank app version fields are rejected`() {
        val missingName = rejection(rawDocument(appVersionName = Missing))
        val blankName = rejection(rawDocument(appVersionName = "   "))
        val missingCode = rejection(rawDocument(appVersionCode = Missing))
        val wrongCode = rejection(rawDocument(appVersionCode = "1"))

        assertTrue(missingName.contains("appVersionName"))
        assertTrue(blankName.contains("appVersionName"))
        assertTrue(missingCode.contains("appVersionCode"))
        assertTrue(wrongCode.contains("appVersionCode"))
    }

    @Test
    fun `encode rejects a manifest with invalid format schema version time or app version`() {
        val sections = sampleSections()

        fun packageWith(
            format: String = MIGRATION_PACKAGE_FORMAT,
            schemaVersion: Int = MIGRATION_PACKAGE_SCHEMA_VERSION,
            exportedAtValue: Long = exportedAt,
            appName: String = appVersionName,
            appCode: Long = appVersionCode,
        ) = MigrationPackage(
            manifest = MigrationManifest(
                exportedAt = exportedAtValue,
                appVersionName = appName,
                appVersionCode = appCode,
                checksums = MigrationChecksums.compute(sections),
                dataSummary = MigrationDataSummary.fromSections(sections)!!,
                mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
                format = format,
                schemaVersion = schemaVersion,
            ),
            sections = sections,
        )

        val cases = listOf(
            "format" to packageWith(format = "lyricautopsy-something-else"),
            "schemaVersion" to packageWith(schemaVersion = 3),
            "exportedAt" to packageWith(exportedAtValue = 0),
            "exportedAt" to packageWith(exportedAtValue = -1),
            "appVersionName" to packageWith(appName = "   "),
            "appVersionCode" to packageWith(appCode = -1),
        )
        cases.forEach { (field, packageValue) ->
            val reason = rejectedEncode(MigrationManifestCodec.encode(packageValue)).reason
            assertTrue("real reason for $field: $reason", reason.contains(field))
        }
    }

    // ---------------------------------------------------------------------
    // AC2 — per-section SHA-256 checksums
    // ---------------------------------------------------------------------

    @Test
    fun `checksums cover every section and tampering names the section`() {
        val sections = sampleSections()
        val text = encode(sections)
        val decoded = MigrationManifestCodec.decode(text) as Valid

        assertEquals(sections.keys, decoded.migrationPackage.manifest.checksums.keys)
        assertTrue(MigrationChecksums.verify(sections, decoded.migrationPackage.manifest.checksums).isEmpty())
        assertTrue(
            decoded.migrationPackage.manifest.checksums.values.all {
                MigrationChecksums.isValidHex(it) && it.length == 64
            },
        )

        val tampered = linkedMapOf<String, String>().apply {
            sections.forEach { (section, value) ->
                put(
                    section,
                    if (section == MigrationSections.TRACKS) {
                        value.replace("t1", "tampered")
                    } else {
                        value
                    },
                )
            }
        }
        assertEquals(
            listOf(MigrationSections.TRACKS),
            MigrationChecksums.verify(tampered, decoded.migrationPackage.manifest.checksums),
        )

        val rejected = rejection(
            rawDocument(
                sections = tampered,
                checksums = decoded.migrationPackage.manifest.checksums,
            ),
        )
        assertTrue("real reason: $rejected", rejected.contains(MigrationSections.TRACKS))
        assertTrue("real reason: $rejected", rejected.contains("校验和"))
    }

    @Test
    fun `checksum and section key sets must match exactly`() {
        val sections = sampleSections()
        val checksums = MigrationChecksums.compute(sections)

        val extraChecksum = rejection(
            rawDocument(sections = sections, checksums = checksums + ("userContent" to checksums.values.first())),
        )
        val missingChecksum = rejection(
            rawDocument(sections = sections, checksums = checksums - MigrationSections.LYRIC_LINES),
        )

        assertTrue("real reason: $extraChecksum", extraChecksum.contains("userContent"))
        assertTrue("real reason: $missingChecksum", missingChecksum.contains(MigrationSections.LYRIC_LINES))
    }

    // ---------------------------------------------------------------------
    // AC3 — data summary and media policy
    // ---------------------------------------------------------------------

    @Test
    fun `data summary and media policy are included and decode`() {
        val sections = sampleSections()
        val text = encode(sections, mediaPolicy = MigrationMediaPolicy.WITH_AUDIO)

        MigrationSections.ALL.forEach { section ->
            assertTrue("missing summary field $section", text.contains("\"$section\":"))
        }
        assertTrue(text.contains("\"mediaPolicy\":\"WITH_AUDIO\""))

        val valid = MigrationManifestCodec.decode(text) as Valid
        assertEquals(1, valid.migrationPackage.manifest.dataSummary.tracks)
        assertEquals(1, valid.migrationPackage.manifest.dataSummary.lyricLines)
        assertEquals(0, valid.migrationPackage.manifest.dataSummary.userContent)
        assertEquals(MigrationMediaPolicy.WITH_AUDIO, valid.migrationPackage.manifest.mediaPolicy)
    }

    @Test
    fun `summary count mismatch rejects and names the section`() {
        val sections = sampleSections()
        val summary = MigrationDataSummary.fromSections(sections)!!

        val mismatch = rejection(rawDocument(sections = sections, summary = summary.copy(tracks = 2)))
        assertTrue("real reason: $mismatch", mismatch.contains(MigrationSections.TRACKS))
        assertTrue("real reason: $mismatch", mismatch.contains("摘要计数"))

        val missingSection = rejection(
            rawDocument(
                sections = linkedMapOf(MigrationSections.TRACKS to sections.getValue(MigrationSections.TRACKS)),
                summary = summary,
                checksums = MigrationChecksums.compute(
                    linkedMapOf(MigrationSections.TRACKS to sections.getValue(MigrationSections.TRACKS)),
                ),
            ),
        )
        assertTrue("real reason: $missingSection", missingSection.contains(MigrationSections.LYRIC_LINES))
    }

    @Test
    fun `unknown media policy is rejected`() {
        val reason = rejection(rawDocument(mediaPolicy = "BOTH"))
        assertTrue("real reason: $reason", reason.contains("mediaPolicy"))
    }

    @Test
    fun `an unknown data section is rejected rather than silently dropped`() {
        val sections = sampleSections().apply { put("mystery", "[]") }
        val reason = rejection(rawDocument(sections = sections))

        assertTrue("real reason: $reason", reason.contains("mystery"))
        assertTrue("real reason: $reason", reason.contains("未知数据段"))
    }

    // ---------------------------------------------------------------------
    // AC4 — empty packages
    // ---------------------------------------------------------------------

    @Test
    fun `empty package cannot be encoded and an empty document is rejected`() {
        val emptySections = linkedMapOf<String, String>()
        val emptyPackage = MigrationPackage(
            manifest = MigrationManifest(
                exportedAt = exportedAt,
                appVersionName = appVersionName,
                appVersionCode = appVersionCode,
                checksums = MigrationChecksums.compute(emptySections),
                dataSummary = MigrationDataSummary.fromSections(emptySections)!!,
                mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
            ),
            sections = emptySections,
        )

        val encodeResult = MigrationManifestCodec.encode(emptyPackage)
        val encodeRejected = rejectedEncode(encodeResult)
        assertTrue(encodeRejected.reason.contains("空"))

        val decodeRejected = rejection(rawDocument(sections = emptySections))
        assertTrue("real reason: $decodeRejected", decodeRejected.contains("空"))
    }

    @Test
    fun `whitespace empty array variants are still rejected as empty packages`() {
        listOf("[ ]", "[\n]").forEach { emptyArrayText ->
            val sections = linkedMapOf(MigrationSections.TRACKS to emptyArrayText)
            val packageValue = MigrationPackage(
                manifest = MigrationManifest(
                    exportedAt = exportedAt,
                    appVersionName = appVersionName,
                    appVersionCode = appVersionCode,
                    checksums = MigrationChecksums.compute(sections),
                    dataSummary = MigrationDataSummary.fromSections(sections)!!,
                    mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
                ),
                sections = sections,
            )

            val reason = rejectedEncode(MigrationManifestCodec.encode(packageValue)).reason
            assertTrue("real reason for '$emptyArrayText': $reason", reason.contains("空"))
        }
    }

    // ---------------------------------------------------------------------
    // Robustness — malformed input and forward-compatible unknown fields
    // ---------------------------------------------------------------------

    @Test
    fun `unknown fields are ignored`() {
        val result = MigrationManifestCodec.decode(
            rawDocument(
                extraRoot = ",\"futureRoot\":{\"keep\":true}",
                extraManifest = ",\"futureManifest\":1",
                extraSummary = ",\"futureSummary\":\"ok\"",
            ),
        )

        assertTrue("real result: $result", result is Valid)
    }

    @Test
    fun `malformed json and non object roots are rejected without throwing`() {
        assertTrue(rejection("{").contains("无法解析"))
        assertTrue(rejection("[]").contains("对象"))
        assertTrue(rejection("\"package\"").contains("对象"))
        assertTrue(rejection("").contains("空"))
    }

    // ---------------------------------------------------------------------
    // Fixtures and a raw-document builder for negative cases
    // ---------------------------------------------------------------------

    private object Missing

    private fun sampleSections(): LinkedHashMap<String, String> = linkedMapOf(
        MigrationSections.TRACKS to "[{\"uuid\":\"t1\"}]",
        MigrationSections.LYRIC_LINES to "[{\"lineKey\":\"l1\"}]",
    )

    private fun encode(
        sections: Map<String, String>,
        mediaPolicy: MigrationMediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
    ): String {
        val result = MigrationManifestCodec.encode(
            MigrationPackage(
                manifest = MigrationManifest(
                    exportedAt = exportedAt,
                    appVersionName = appVersionName,
                    appVersionCode = appVersionCode,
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

    private fun validDecode(text: String): Valid {
        val result = MigrationManifestCodec.decode(text)
        return result as? Valid ?: throw AssertionError("expected Valid, got $result")
    }

    private fun rejection(text: String): String {
        val result = MigrationManifestCodec.decode(text)
        return (result as? Rejected ?: throw AssertionError("expected rejection, got $result")).reason
    }

    private fun rejectedEncode(result: MigrationPackageEncode): MigrationPackageEncode.Rejected =
        result as? MigrationPackageEncode.Rejected
            ?: throw AssertionError("expected encode rejection, got $result")

    private fun rawDocument(
        sections: Map<String, String> = sampleSections(),
        summary: MigrationDataSummary? = null,
        checksums: Map<String, String>? = null,
        format: Any? = MIGRATION_PACKAGE_FORMAT,
        schemaVersion: Any? = MIGRATION_PACKAGE_SCHEMA_VERSION,
        exportedAt: Any? = this.exportedAt,
        appVersionName: Any? = this.appVersionName,
        appVersionCode: Any? = this.appVersionCode,
        mediaPolicy: Any? = "METADATA_ONLY",
        extraRoot: String = "",
        extraManifest: String = "",
        extraSummary: String = "",
    ): String {
        val actualSummary = summary ?: MigrationDataSummary.fromSections(sections)!!
        val actualChecksums = checksums ?: MigrationChecksums.compute(sections)
        val counts = actualSummary.allCounts()
        val summaryJson = buildString {
            append('{')
            MigrationSections.ALL.toList().forEachIndexed { index, section ->
                if (index > 0) append(',')
                append(json(section)).append(':').append(counts[index])
            }
            append(extraSummary)
            append('}')
        }
        return buildString {
            append("{\"manifest\":{")
            appendField("format", format)
            appendField("schemaVersion", schemaVersion)
            appendField("exportedAt", exportedAt)
            appendField("appVersionName", appVersionName)
            appendField("appVersionCode", appVersionCode)
            append(",\"checksums\":").append(objectJson(actualChecksums))
            append(",\"dataSummary\":").append(summaryJson)
            append(",\"mediaPolicy\":").append(json(mediaPolicy))
            append(extraManifest)
            append("},\"sections\":").append(objectJson(sections))
            append(extraRoot)
            append('}')
        }
    }

    private fun StringBuilder.appendField(key: String, value: Any?) {
        if (value === Missing) return
        if (isNotEmpty() && this[length - 1] != '{' && this[length - 1] != ',') append(',')
        append(json(key)).append(':').append(json(value))
    }

    private fun objectJson(values: Map<String, String>): String = buildString {
        append('{')
        values.toSortedMap().forEach { (key, value) ->
            if (length > 1) append(',')
            append(json(key)).append(':').append(json(value))
        }
        append('}')
    }

    private fun json(value: Any?): String = when (value) {
        is String -> Json.write(JsonValue.Str(value))
        null -> "null"
        else -> value.toString()
    }
}
