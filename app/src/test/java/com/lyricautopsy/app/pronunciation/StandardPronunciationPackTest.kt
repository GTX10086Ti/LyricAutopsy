package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.data.PronunciationPackEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.vocabulary.VocabularyHeadwordNormalizer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StandardPronunciationPackTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val probe = PronunciationAudioProbe { file ->
        val bytes = file.readBytes()
        when {
            bytes.isEmpty() -> PronunciationAudioProbeResult.Unplayable("空文件")
            bytes.startsWithAscii("BAD") -> PronunciationAudioProbeResult.Unplayable("无法解码")
            else -> PronunciationAudioProbeResult.Playable(1_000L + bytes.size)
        }
    }

    private fun ByteArray.startsWithAscii(prefix: String): Boolean {
        val expected = prefix.toByteArray(Charsets.US_ASCII)
        if (size < expected.size) return false
        return expected.indices.all { this[it] == expected[it] }
    }

    private fun manifest(
        formatVersion: Int = 1,
        packageId: String = "lyricautopsy.ja.test",
        version: String = "1.0.0",
        name: String = "日语测试发音包",
        language: String = "ja",
        type: String = "pronunciation",
        author: String? = "LyricAutopsy",
    ): String = buildString {
        append("{")
        append("\"formatVersion\":").append(formatVersion).append(",")
        append("\"packageId\":\"").append(packageId).append("\",")
        append("\"version\":\"").append(version).append("\",")
        append("\"name\":\"").append(name).append("\",")
        append("\"language\":\"").append(language).append("\",")
        append("\"type\":\"").append(type).append("\"")
        if (author != null) append(",\"author\":\"").append(author).append("\"")
        append("}")
    }

    private fun csv(vararg rows: String, header: String = "recording_id,headword,reading,label,audio"): ByteArray =
        (listOf(header) + rows).joinToString("\n").toByteArray(Charsets.UTF_8)

    private fun zipFile(
        entries: List<Pair<String, ByteArray>>,
        name: String = "pack.zip",
    ): File {
        val file = temp.newFile(name)
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            entries.forEach { (entryName, bytes) ->
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    private fun open(
        file: File,
        limits: StandardPronunciationZipLimits = StandardPronunciationZipLimits.DEFAULT,
    ): PronunciationPackOpenOutcome {
        val source = FileZipByteSource(file)
        return try {
            openStandardPronunciationPack(source, limits)
        } finally {
            runCatching { source.close() }
        }
    }

    private fun inspect(
        file: File,
        existing: ExistingInstalledPack? = null,
        availableBytes: Long? = 10_000_000L,
        limits: StandardPronunciationZipLimits = StandardPronunciationZipLimits.DEFAULT,
        archivePrivateBytes: Long = 0L,
        generateUuid: () -> String = { java.util.UUID.randomUUID().toString() },
    ): PronunciationPackInspectionOutcome {
        val source = FileZipByteSource(file)
        return try {
            when (val opened = openStandardPronunciationPack(source, limits)) {
                is PronunciationPackOpenOutcome.Rejected ->
                    PronunciationPackInspectionOutcome.Rejected(opened.reason)
                is PronunciationPackOpenOutcome.Opened -> {
                    val inspector = StandardPronunciationPackInspector(probe, limits)
                    inspector.inspect(
                        opened = opened.pack,
                        archiveFileName = file.name,
                        archivePath = file.absolutePath,
                        archivePrivateBytes = archivePrivateBytes,
                        workDir = temp.newFolder(),
                        existing = existing,
                        availableBytes = availableBytes,
                        generateUuid = generateUuid,
                    )
                }
            }
        } finally {
            runCatching { source.close() }
        }
    }

    private fun preview(outcome: PronunciationPackInspectionOutcome): PronunciationPackPreview {
        assertTrue("expected preview, got $outcome", outcome is PronunciationPackInspectionOutcome.Preview)
        return (outcome as PronunciationPackInspectionOutcome.Preview).preview
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHexLower()

    private fun existingPack(
        language: String = "ja",
        packageId: String = "lyricautopsy.ja.test",
        version: String = "1.0.0",
        name: String = "日语测试发音包",
        generation: String = "gen-old",
        recordings: List<PronunciationRecordingEntity>,
        root: File,
    ): ExistingInstalledPack = ExistingInstalledPack(
        pack = PronunciationPackEntity(
            packUuid = "pack-existing",
            language = language,
            packageId = packageId,
            version = version,
            displayName = name,
            enabled = true,
            priority = 0,
            generation = generation,
        ),
        recordings = recordings,
        rootDir = root,
    )

    private fun existingRecording(
        uuid: String = "rec-1",
        packUuid: String = "pack-existing",
        sourceId: String = "ja-1",
        normalizedForm: String = "残る",
        readingKey: String? = "のこる",
        label: String = "女声",
        sourceOrder: Int = 0,
        sha: String,
        bytes: ByteArray,
        relativePath: String,
        durationMs: Long = 1_000L + bytes.size,
    ): PronunciationRecordingEntity = PronunciationRecordingEntity(
        recordingUuid = uuid,
        packUuid = packUuid,
        sourceId = sourceId,
        normalizedForm = normalizedForm,
        readingKey = readingKey,
        label = label,
        sourceOrder = sourceOrder,
        contentSha256 = sha,
        byteSize = bytes.size.toLong(),
        durationMs = durationMs,
        relativePath = relativePath,
    )

    @Test
    fun validJapaneseArchiveParsesManifestTableAndMatchKeys() {
        val audio1 = "AUDIO-1".toByteArray()
        val audio2 = "AUDIO-22".toByteArray()
        val table = (
            "\uFEFFrecording_id,headword,reading,label,audio\r\n" +
                "ja-1,残る,のこる,女声,audio/ja1.mp3\r\n" +
                "ja-2,明日, あした ,\"男声, 低\",audio/ja2.mp3\r\n"
            ).toByteArray(Charsets.UTF_8)
        val file = zipFile(
            listOf(
                "manifest.json" to manifest().toByteArray(),
                "pronunciation.csv" to table,
                "audio/ja1.mp3" to audio1,
                "audio/ja2.mp3" to audio2,
                "LICENSE.txt" to "CC BY-SA".toByteArray(),
            ),
        )
        val result = preview(inspect(file))

        assertEquals("lyricautopsy.ja.test", result.manifest.packageId)
        assertEquals("1.0.0", result.manifest.version)
        assertEquals("日语测试发音包", result.manifest.name)
        assertEquals("ja", result.manifest.language)
        assertEquals("pronunciation", result.manifest.type)
        assertEquals("LyricAutopsy", result.manifest.author)
        assertEquals(2, result.validCount)
        assertEquals(0, result.rejectedCount)
        assertEquals(SupportedLanguage.JAPANESE, result.language)
        assertTrue(result.needsNewGeneration)
        assertNotNull(result.generation)
        assertFalse(result.isIdentical)
        assertEquals("新安装", result.statusLabel)
        assertEquals(result.accepted.sumOf { it.byteSize }, result.installedBytes)
        assertEquals(result.installedBytes, result.peakBytes)
        assertEquals(0L, result.existingPackBytes)
        assertTrue(result.canConfirm(acknowledged = false))
        assertEquals("ja-1", result.accepted[0].sourceId)
        assertEquals(VocabularyHeadwordNormalizer.normalize(SupportedLanguage.JAPANESE, "残る"), result.accepted[0].normalizedForm)
        assertEquals("のこる", result.accepted[0].readingKey)
        assertEquals("女声", result.accepted[0].label)
        assertEquals(0, result.accepted[0].sourceOrder)
        assertEquals(sha256(audio1), result.accepted[0].contentSha256)
        assertEquals(audio1.size.toLong(), result.accepted[0].byteSize)
        assertEquals(1_000L + audio1.size, result.accepted[0].durationMs)
        assertEquals("あした", result.accepted[1].readingKey)
        assertEquals("男声, 低", result.accepted[1].label)
        assertEquals(1, result.accepted[1].sourceOrder)
        val generation = result.generation!!
        assertTrue(result.plannedRecordings.all { it.copyFromArchive })
        assertTrue(result.plannedRecordings.all { it.relativePath.startsWith("packs/ja/$generation/") })
        assertTrue(result.plannedRecordings[0].relativePath.endsWith(".mp3"))
        assertEquals(2, result.plannedRecordings.map { it.recordingUuid }.distinct().size)
    }

    @Test
    fun validEnglishArchiveNormalizesHeadwordAndReadingKey() {
        val audio = "EN-AUDIO".toByteArray()
        val file = zipFile(
            listOf(
                "manifest.json" to manifest(
                    packageId = "lyricautopsy.en.test",
                    name = "English Test Pack",
                    language = "en",
                    author = null,
                ).toByteArray(),
                "pronunciation.csv" to csv(
                    "en-1,Record, ˈrɛkɔːd ,男声,audio/record.mp3",
                    "en-2,café,e\u0301,女声,audio/cafe.mp3",
                ),
                "audio/record.mp3" to audio,
                "audio/cafe.mp3" to audio,
            ),
        )
        val result = preview(inspect(file))

        assertEquals("en", result.manifest.language)
        assertNull(result.manifest.author)
        assertEquals(2, result.validCount)
        assertEquals("record", result.accepted[0].normalizedForm)
        assertEquals("ˈrɛkɔːd", result.accepted[0].readingKey)
        assertEquals(VocabularyHeadwordNormalizer.normalize(SupportedLanguage.ENGLISH, "café"), result.accepted[1].normalizedForm)
        assertEquals("é", result.accepted[1].readingKey)
    }

    @Test
    fun manifestValidationRejectsUnsupportedOrMalformedFields() {
        val cases = listOf(
            "{\"formatVersion\":2,\"packageId\":\"p\",\"version\":\"1\",\"name\":\"n\",\"language\":\"ja\",\"type\":\"pronunciation\"}" to "格式版本",
            "{\"packageId\":\"p\",\"version\":\"1\",\"name\":\"n\",\"language\":\"ja\",\"type\":\"pronunciation\"}" to "formatVersion",
            "{\"formatVersion\":1,\"version\":\"1\",\"name\":\"n\",\"language\":\"ja\",\"type\":\"pronunciation\"}" to "packageId",
            "{\"formatVersion\":1,\"packageId\":\"p\",\"version\":\" \",\"name\":\"n\",\"language\":\"ja\",\"type\":\"pronunciation\"}" to "version",
            "{\"formatVersion\":1,\"packageId\":\"p\",\"version\":\"1\",\"language\":\"ja\",\"type\":\"pronunciation\"}" to "name",
            "{\"formatVersion\":1,\"packageId\":\"p\",\"version\":\"1\",\"name\":\"n\",\"language\":\"fr\",\"type\":\"pronunciation\"}" to "语言",
            "{\"formatVersion\":1,\"packageId\":\"p\",\"version\":\"1\",\"name\":\"n\",\"language\":\"ja\",\"type\":\"dictionary\"}" to "暂不支持 dictionary",
            "{\"formatVersion\":1,\"packageId\":\"p\",\"version\":\"1\",\"name\":\"n\",\"language\":\"ja\",\"type\":\"combined\"}" to "暂不支持 combined",
            "{\"formatVersion\":1,\"packageId\":\"p\",\"version\":\"1\",\"name\":\"n\",\"language\":\"ja\",\"type\":\"other\"}" to "不支持的资源包类型",
            "{not json" to "JSON",
            "[]" to "顶层",
            "{\"formatVersion\":1,\"packageId\":\"p\",\"version\":\"1\",\"name\":\"n\",\"language\":\"ja\",\"type\":\"pronunciation\",\"author\":5}" to "author",
        )
        cases.forEach { (json, expected) ->
            val parsed = parseStandardManifest(json)
            assertTrue("expected rejection for $json, got $parsed", parsed is ManifestParseResult.Rejected)
            assertTrue(
                "unexpected reason: ${(parsed as ManifestParseResult.Rejected).reason}",
                parsed.reason.contains(expected),
            )
        }
        assertTrue(parseStandardManifest(manifest(author = null)) is ManifestParseResult.Valid)
        assertTrue(parseStandardManifest("\uFEFF" + manifest()) is ManifestParseResult.Valid)
    }

    @Test
    fun tableValidationRejectsFatalShapeAndListsRowErrors() {
        val manifestValue = (parseStandardManifest(manifest()) as ManifestParseResult.Valid).manifest
        val limits = StandardPronunciationZipLimits.DEFAULT

        fun parse(text: String) = parsePronunciationTable(text.toByteArray(), manifestValue, limits)

        assertTrue(parse("").fatalReason!!.contains("为空"))
        assertTrue(parse("recording_id,headword,reading,label,audio\n").fatalReason!!.contains("没有录音记录"))
        assertTrue(parse("recording_id,headword,audio\nja-1,残る,audio/a.mp3\n").fatalReason!!.contains("表头"))
        assertTrue(
            parse("recording_id,headword,reading,label,audio,extra\nja-1,残る,のこる,女声,audio/a.mp3,x\n")
                .fatalReason!!.contains("表头"),
        )
        assertTrue(
            parse(
                "recording_id,headword,reading,label,audio\n" +
                    "ja-1,残る,のこる,女声,audio/a.mp3\n" +
                    "ja-1,明日,あした,女声,audio/b.mp3\n",
            ).fatalReason!!.contains("recording_id 重复"),
        )
        assertTrue(
            parse(
                "recording_id,headword,reading,label,audio\n" +
                    "ja-1,残る,のこる,女声,../evil.mp3\n",
            ).fatalReason!!.contains("超出压缩包范围"),
        )
        assertTrue(
            parse(
                "recording_id,headword,reading,label,audio\n" +
                    "ja-1,残る,のこる,女声,/abs.mp3\n",
            ).fatalReason!!.contains("绝对路径"),
        )
        assertTrue(
            parse(
                "recording_id,headword,reading,label,audio\n" +
                    "ja-1,残る,のこる,女声,audio\\evil.mp3\n",
            ).fatalReason!!.contains("反斜杠"),
        )

        val rowErrors = parse(
            "recording_id,headword,reading,label,audio\n" +
                "ja-1,残る,のこる,女声,audio/a.mp3\n" +
                ",明日,あした,女声,audio/b.mp3\n" +
                "ja-3,,あした,女声,audio/c.mp3\n" +
                "ja-4,明日,あした,女声,\n" +
                "ja-5,明日,あした,女声,manifest.json\n" +
                "ja-6,明日,あした,女声\n",
        )
        assertNull(rowErrors.fatalReason)
        assertEquals(6, rowErrors.rows.size)
        assertEquals(5, rowErrors.rows.count { it.errorKind == PronunciationPackErrorKind.INVALID_ROW })
        assertTrue(rowErrors.rows[4].errorReason!!.contains("冲突"))
        assertTrue(rowErrors.rows[5].errorReason!!.contains("列数不符"))
    }

    @Test
    fun structuralArchiveRejectionsAreExplicit() {
        val validEntries = listOf(
            "manifest.json" to manifest().toByteArray(),
            "pronunciation.csv" to csv("ja-1,残る,のこる,女声,audio/a.mp3"),
            "audio/a.mp3" to "AUDIO".toByteArray(),
        )
        assertTrue(inspect(zipFile(validEntries.drop(1), "no-manifest.zip")) is PronunciationPackInspectionOutcome.Rejected)
        assertTrue(inspect(zipFile(validEntries.filter { it.first != "pronunciation.csv" }, "no-table.zip")) is PronunciationPackInspectionOutcome.Rejected)
        assertTrue(inspect(temp.newFile("not-zip.zip").apply { writeBytes(ByteArray(64) { 7 }) }) is PronunciationPackInspectionOutcome.Rejected)

        fun rawEntries(
            extra: List<RawEntry> = emptyList(),
            manifestBytes: ByteArray = manifest().toByteArray(),
            tableBytes: ByteArray = csv("ja-1,残る,のこる,女声,audio/a.mp3"),
        ) = listOf(
            RawEntry("manifest.json", manifestBytes),
            RawEntry("pronunciation.csv", tableBytes),
            RawEntry("audio/a.mp3", "AUDIO".toByteArray()),
        ) + extra

        fun rawInspect(
            entries: List<RawEntry>,
            eocd: EocdOptions = EocdOptions(),
            limits: StandardPronunciationZipLimits = StandardPronunciationZipLimits.DEFAULT,
        ): PronunciationPackInspectionOutcome {
            val file = temp.newFile("raw-${System.nanoTime()}.zip")
            writeRawZip(file, entries, eocd)
            return inspect(file, limits = limits)
        }

        fun assertRejected(outcome: PronunciationPackInspectionOutcome, contains: String) {
            assertTrue("expected rejection containing $contains, got $outcome", outcome is PronunciationPackInspectionOutcome.Rejected)
            assertTrue((outcome as PronunciationPackInspectionOutcome.Rejected).reason, outcome.reason.contains(contains))
        }

        assertRejected(rawInspect(rawEntries(extra = listOf(RawEntry("../evil.mp3", "x".toByteArray())))), "超出压缩包范围")
        assertRejected(rawInspect(rawEntries(extra = listOf(RawEntry("/abs.mp3", "x".toByteArray())))), "绝对路径")
        assertRejected(rawInspect(rawEntries(extra = listOf(RawEntry("audio\\evil.mp3", "x".toByteArray())))), "反斜杠")
        assertRejected(rawInspect(rawEntries(extra = listOf(RawEntry("C:/evil.mp3", "x".toByteArray())))), "盘符")
        assertRejected(
            rawInspect(rawEntries(extra = listOf(RawEntry("audio/a.mp3", "OTHER".toByteArray())))),
            "重复或冲突",
        )
        assertRejected(
            rawInspect(rawEntries(extra = listOf(RawEntry("audio//a.mp3", "OTHER".toByteArray())))),
            "重复或冲突",
        )
        assertRejected(
            rawInspect(rawEntries(extra = listOf(RawEntry("./manifest.json", manifest().toByteArray())))),
            "重复或冲突",
        )
        assertRejected(
            rawInspect(rawEntries(extra = listOf(RawEntry("audio/enc.mp3", "x".toByteArray(), flags = 1)))),
            "加密",
        )
        assertRejected(
            rawInspect(rawEntries(extra = listOf(RawEntry("audio/bad-method.mp3", "x".toByteArray(), method = 99)))),
            "压缩方式",
        )
        assertRejected(
            rawInspect(
                listOf(
                    RawEntry("manifest.json", manifest().toByteArray()),
                    RawEntry("pronunciation.csv", csv("ja-1,残る,のこる,女声,audio/a.mp3")),
                    RawEntry("audio/a.mp3", "AUDIO".toByteArray(), crcOverride = 123L),
                ),
            ),
            "校验和",
        )
        assertRejected(
            rawInspect(
                listOf(
                    RawEntry("manifest.json", manifest().toByteArray()),
                    RawEntry("pronunciation.csv", csv("ja-1,残る,のこる,女声,audio/a.mp3")),
                    RawEntry(
                        "audio/a.mp3",
                        ByteArray(200) { 1 },
                        declaredUncompressed = 10L,
                    ),
                ),
            ),
            "展开大小",
        )
        assertRejected(
            rawInspect(rawEntries(extra = listOf(RawEntry("audio/local-name.mp3", "x".toByteArray(), localName = "audio/other.mp3")))),
            "名称不一致",
        )
        assertRejected(rawInspect(rawEntries(), EocdOptions(diskNumber = 1)), "分卷")
        assertRejected(rawInspect(rawEntries(), EocdOptions(centralDisk = 1)), "分卷")
        assertRejected(rawInspect(rawEntries(), EocdOptions(totalEntries = 0xFFFF)), "ZIP64")
        assertRejected(rawInspect(rawEntries(), EocdOptions(zip64Locator = true)), "ZIP64")
        assertRejected(
            rawInspect(
                rawEntries(extra = listOf(RawEntry("extra.txt", "x".toByteArray()))),
                limits = StandardPronunciationZipLimits.DEFAULT.copy(maxEntries = 3),
            ),
            "条目过多",
        )
        assertRejected(
            rawInspect(
                rawEntries(extra = listOf(RawEntry("audio/b.mp3", ByteArray(100) { 2 }))),
                limits = StandardPronunciationZipLimits.DEFAULT.copy(maxExpandedBytes = 80),
            ),
            "展开后超过",
        )
        assertRejected(
            rawInspect(
                rawEntries(),
                limits = StandardPronunciationZipLimits.DEFAULT.copy(maxArchiveBytes = 10),
            ),
            "超过大小上限",
        )
        // A structurally valid raw archive still opens.
        val ok = rawInspect(rawEntries())
        assertTrue(ok is PronunciationPackInspectionOutcome.Preview)
    }

    @Test
    fun mediaFailuresAreListedAndRequireAcknowledgement() {
        val audio = "GOOD".toByteArray()
        val file = zipFile(
            listOf(
                "manifest.json" to manifest().toByteArray(),
                "pronunciation.csv" to csv(
                    "ja-1,残る,のこる,女声,audio/good.mp3",
                    "ja-2,明日,あした,女声,audio/missing.mp3",
                    "ja-3,生,なま,女声,audio/bad.mp3",
                ),
                "audio/good.mp3" to audio,
                "audio/bad.mp3" to "BAD-DATA".toByteArray(),
            ),
        )
        val result = preview(inspect(file))

        assertEquals(1, result.validCount)
        assertEquals(2, result.rejectedCount)
        assertTrue(result.requiresAcknowledgement)
        assertFalse(result.canConfirm(acknowledged = false))
        assertTrue(result.canConfirm(acknowledged = true))
        assertEquals(
            listOf(PronunciationPackErrorKind.MISSING_FILE, PronunciationPackErrorKind.UNDECODABLE),
            result.rejected.map { it.kind },
        )
        assertEquals(3, result.rejected[0].sourceRowNumber)
        assertEquals("音频文件不存在：audio/missing.mp3", result.rejected[0].reason)
        assertEquals("无法解码", result.rejected[1].reason)
        assertTrue(result.rejectionSummary().contains("缺失 1 个"))
        assertTrue(result.rejectionSummary().contains("无法解码 1 个"))

        val allBad = zipFile(
            listOf(
                "manifest.json" to manifest().toByteArray(),
                "pronunciation.csv" to csv("ja-1,残る,のこる,女声,audio/bad.mp3"),
                "audio/bad.mp3" to "BAD".toByteArray(),
            ),
            "all-bad.zip",
        )
        val rejected = inspect(allBad)
        assertTrue(rejected is PronunciationPackInspectionOutcome.Rejected)
        rejected as PronunciationPackInspectionOutcome.Rejected
        assertTrue(rejected.reason.contains("没有可用的录音文件"))
        assertTrue(rejected.details.single().contains("无法解码"))

        val crcBroken = temp.newFile("crc-broken.zip")
        writeRawZip(
            crcBroken,
            listOf(
                RawEntry("manifest.json", manifest().toByteArray()),
                RawEntry("pronunciation.csv", csv("ja-1,残る,のこる,女声,audio/a.mp3")),
                RawEntry("audio/a.mp3", "AUDIO".toByteArray(), crcOverride = 5L),
            ),
        )
        val crcOutcome = inspect(crcBroken)
        assertTrue(crcOutcome is PronunciationPackInspectionOutcome.Rejected)
        assertTrue((crcOutcome as PronunciationPackInspectionOutcome.Rejected).reason.contains("压缩包条目损坏"))
    }

    @Test
    fun reimportIdenticalContentIsNoOpAndKeepsIdentity() {
        val audio = "AUDIO-1".toByteArray()
        val file = zipFile(
            listOf(
                "manifest.json" to manifest().toByteArray(),
                "pronunciation.csv" to csv("ja-1,残る,のこる,女声,audio/ja1.mp3"),
                "audio/ja1.mp3" to audio,
            ),
        )
        val root = temp.newFolder("root")
        val relativePath = "packs/ja/gen-old/rec-1.mp3"
        File(root, relativePath).apply {
            parentFile?.mkdirs()
            writeBytes(audio)
        }
        val existing = existingPack(
            recordings = listOf(
                existingRecording(
                    sha = sha256(audio),
                    bytes = audio,
                    relativePath = relativePath,
                ),
            ),
            root = root,
        )
        val result = preview(inspect(file, existing = existing, archivePrivateBytes = 50L))

        assertFalse(result.needsNewGeneration)
        assertTrue(result.isIdentical)
        assertEquals("内容一致，无需更改", result.statusLabel)
        assertEquals("gen-old", result.generation)
        assertEquals(0, result.removals)
        assertEquals(1, result.retained)
        assertEquals(0, result.additions)
        assertEquals(0L, result.spaceRequiredBytes)
        assertEquals(result.installedBytes + 50L, result.peakBytes)
        assertEquals("rec-1", result.plannedRecordings.single().recordingUuid)
        assertEquals(relativePath, result.plannedRecordings.single().relativePath)
        assertFalse(result.plannedRecordings.single().copyFromArchive)
        assertTrue(result.plannedRecordings.single().preservedExisting)
    }

    @Test
    fun labelOnlyChangeKeepsUuidAndFilesWithoutNewGeneration() {
        val audio = "AUDIO-1".toByteArray()
        val file = zipFile(
            listOf(
                "manifest.json" to manifest().toByteArray(),
                "pronunciation.csv" to csv("ja-1,残る,のこる,男声,audio/renamed.mp3"),
                "audio/renamed.mp3" to audio,
            ),
        )
        val root = temp.newFolder("root")
        val relativePath = "packs/ja/gen-old/rec-1.mp3"
        File(root, relativePath).apply {
            parentFile?.mkdirs()
            writeBytes(audio)
        }
        val existing = existingPack(
            recordings = listOf(
                existingRecording(
                    label = "女声",
                    sha = sha256(audio),
                    bytes = audio,
                    relativePath = relativePath,
                ),
            ),
            root = root,
        )
        val result = preview(inspect(file, existing = existing))

        assertFalse(result.needsNewGeneration)
        assertFalse(result.isIdentical)
        assertEquals("gen-old", result.generation)
        assertEquals("rec-1", result.plannedRecordings.single().recordingUuid)
        assertEquals(relativePath, result.plannedRecordings.single().relativePath)
        assertEquals("男声", result.accepted.single().label)
        assertEquals(1, result.retained)
        assertEquals(0, result.removals)
    }

    @Test
    fun changedBytesPreserveCompatibleUuidButUseNewGeneration() {
        val oldAudio = "OLD-AUDIO".toByteArray()
        val newAudio = "NEW-AUDIO-LONGER".toByteArray()
        val file = zipFile(
            listOf(
                "manifest.json" to manifest().toByteArray(),
                "pronunciation.csv" to csv(
                    "ja-1,残る,のこる,女声,audio/new.mp3",
                    "ja-2,明日,あした,女声,audio/ashita.mp3",
                ),
                "audio/new.mp3" to newAudio,
                "audio/ashita.mp3" to "ASHITA".toByteArray(),
            ),
        )
        val root = temp.newFolder("root")
        val oldPath = "packs/ja/gen-old/rec-1.mp3"
        File(root, oldPath).apply {
            parentFile?.mkdirs()
            writeBytes(oldAudio)
        }
        val existing = existingPack(
            recordings = listOf(
                existingRecording(
                    sha = sha256(oldAudio),
                    bytes = oldAudio,
                    relativePath = oldPath,
                ),
            ),
            root = root,
        )
        val result = preview(inspect(file, existing = existing))

        assertTrue(result.needsNewGeneration)
        assertFalse(result.isIdentical)
        assertEquals("更新已有发音包", result.statusLabel)
        assertNotEquals("gen-old", result.generation)
        assertEquals(2, result.plannedRecordings.size)
        val preserved = result.plannedRecordings.first { it.accepted.sourceId == "ja-1" }
        assertTrue(preserved.preservedExisting)
        assertEquals("rec-1", preserved.recordingUuid)
        assertNotEquals(oldPath, preserved.relativePath)
        assertTrue(preserved.relativePath.startsWith("packs/ja/${result.generation}/rec-1."))
        val added = result.plannedRecordings.first { it.accepted.sourceId == "ja-2" }
        assertFalse(added.preservedExisting)
        assertNotEquals("rec-1", added.recordingUuid)
        assertEquals(1, result.additions)
        assertEquals(1, result.retained)
        assertEquals(0, result.removals)
        assertEquals(0, result.removedRecordingUuids.size)
        assertEquals(result.installedBytes + existing.recordings.sumOf { it.byteSize }, result.peakBytes)
    }

    @Test
    fun incompatibleReadingOrRemovedSourceReplacesIdentity() {
        val audio = "AUDIO-1".toByteArray()
        val file = zipFile(
            listOf(
                "manifest.json" to manifest().toByteArray(),
                "pronunciation.csv" to csv("ja-1,残る,あす,女声,audio/a.mp3"),
                "audio/a.mp3" to audio,
            ),
        )
        val root = temp.newFolder("root")
        val oldPath = "packs/ja/gen-old/rec-1.mp3"
        File(root, oldPath).apply {
            parentFile?.mkdirs()
            writeBytes(audio)
        }
        val existing = existingPack(
            recordings = listOf(
                existingRecording(
                    uuid = "rec-1",
                    sourceId = "ja-1",
                    readingKey = "のこる",
                    sha = sha256(audio),
                    bytes = audio,
                    relativePath = oldPath,
                ),
                existingRecording(
                    uuid = "rec-2",
                    sourceId = "ja-old",
                    normalizedForm = "明日",
                    readingKey = "あした",
                    sourceOrder = 1,
                    sha = sha256(audio),
                    bytes = audio,
                    relativePath = "packs/ja/gen-old/rec-2.mp3",
                ),
            ),
            root = root,
        )
        val result = preview(inspect(file, existing = existing))

        assertTrue(result.needsNewGeneration)
        assertEquals(setOf("rec-1", "rec-2"), result.removedRecordingUuids.toSet())
        assertEquals(2, result.removals)
        val planned = result.plannedRecordings.single()
        assertFalse(planned.preservedExisting)
        assertNotEquals("rec-1", planned.recordingUuid)
        assertEquals(0, result.retained)
        assertEquals(1, result.additions)
    }

    @Test
    fun nullReadingKeyMatchesNullReadingKey() {
        val audio = "AUDIO-1".toByteArray()
        val file = zipFile(
            listOf(
                "manifest.json" to manifest().toByteArray(),
                "pronunciation.csv" to csv("ja-1,残る,,女声,audio/a.mp3"),
                "audio/a.mp3" to audio,
            ),
        )
        val root = temp.newFolder("root")
        val relativePath = "packs/ja/gen-old/rec-1.mp3"
        File(root, relativePath).apply {
            parentFile?.mkdirs()
            writeBytes(audio)
        }
        val existing = existingPack(
            recordings = listOf(
                existingRecording(
                    readingKey = null,
                    sha = sha256(audio),
                    bytes = audio,
                    relativePath = relativePath,
                ),
            ),
            root = root,
        )
        val result = preview(inspect(file, existing = existing))

        assertNull(result.accepted.single().readingKey)
        assertTrue(result.isIdentical)
        assertFalse(result.needsNewGeneration)
        assertEquals("rec-1", result.plannedRecordings.single().recordingUuid)
    }

    @Test
    fun insufficientSpaceBlocksConfirmationAndCountsStaging() {
        val audio = "AUDIO-1".toByteArray()
        val file = zipFile(
            listOf(
                "manifest.json" to manifest().toByteArray(),
                "pronunciation.csv" to csv("ja-1,残る,のこる,女声,audio/a.mp3"),
                "audio/a.mp3" to audio,
            ),
        )
        val result = preview(inspect(file, availableBytes = 1L, archivePrivateBytes = 20L))

        assertTrue(result.spaceBlocked)
        assertFalse(result.canInstall)
        assertFalse(result.canConfirm(acknowledged = true))
        assertEquals(audio.size.toLong(), result.spaceRequiredBytes)
        assertEquals(audio.size.toLong() + 20L, result.peakBytes)
    }

    @Test
    fun archivePathRulesAndRelativePathShape() {
        assertTrue(checkArchivePath("audio/a.mp3", 1024, false) is ArchivePathCheck.Valid)
        assertTrue(checkArchivePath("audio//a.mp3", 1024, false) is ArchivePathCheck.Valid)
        assertTrue((checkArchivePath("audio//a.mp3", 1024, false) as ArchivePathCheck.Valid).path == "audio/a.mp3")
        assertTrue(checkArchivePath("../a.mp3", 1024, false) is ArchivePathCheck.Traversal)
        assertTrue(checkArchivePath("audio/../../a.mp3", 1024, false) is ArchivePathCheck.Traversal)
        assertTrue(checkArchivePath("/a.mp3", 1024, false) is ArchivePathCheck.Traversal)
        assertTrue(checkArchivePath("audio\\a.mp3", 1024, false) is ArchivePathCheck.Traversal)
        assertTrue(checkArchivePath("D:/a.mp3", 1024, false) is ArchivePathCheck.Traversal)
        assertTrue(checkArchivePath("audio/a.mp3/", 1024, false) is ArchivePathCheck.Malformed)
        assertTrue(checkArchivePath("", 1024, false) is ArchivePathCheck.Blank)
        assertTrue(checkArchivePath("audio/", 1024, true) is ArchivePathCheck.Valid)
        assertEquals("packs/ja/gen/uuid.mp3", buildPackRelativePath("ja", "gen", "uuid", "audio/x.MP3"))
        assertEquals("packs/en/gen/uuid.audio", buildPackRelativePath("en", "gen", "uuid", "audio/x"))
        assertEquals("packs/en/gen/uuid.audio", buildPackRelativePath("en", "gen", "uuid", "audio/x.toolong"))
        assertEquals("1.0 KB", formatByteSize(1024))
        assertEquals("1.5 MB", formatByteSize(1024L * 1024L + 512L * 1024L))
        assertEquals("512 B", formatByteSize(512))
    }

    // --- Raw ZIP builder for rejection cases ---------------------------------

    private data class RawEntry(
        val name: String,
        val data: ByteArray,
        val method: Int = 8,
        val flags: Int = 0,
        val crcOverride: Long? = null,
        val declaredCompressed: Long? = null,
        val declaredUncompressed: Long? = null,
        val localName: String = name,
        val localFlags: Int = flags,
        val localMethod: Int = method,
        val extra: ByteArray = ByteArray(0),
    )

    private data class EocdOptions(
        val diskNumber: Int = 0,
        val centralDisk: Int = 0,
        val entriesOnDisk: Int? = null,
        val totalEntries: Int? = null,
        val centralSize: Long? = null,
        val centralOffset: Long? = null,
        val comment: ByteArray = ByteArray(0),
        val zip64Locator: Boolean = false,
    )

    private fun writeRawZip(file: File, entries: List<RawEntry>, eocd: EocdOptions = EocdOptions()) {
        val output = ByteArrayOutputStream()
        val central = ByteArrayOutputStream()
        for (entry in entries) {
            val compressed = compress(entry.data, entry.method)
            val nameBytes = entry.name.toByteArray(Charsets.UTF_8)
            val localNameBytes = entry.localName.toByteArray(Charsets.UTF_8)
            val crc = entry.crcOverride ?: CRC32().apply { update(entry.data) }.value
            val compressedSize = entry.declaredCompressed ?: compressed.size.toLong()
            val uncompressedSize = entry.declaredUncompressed ?: entry.data.size.toLong()
            val localOffset = output.size().toLong()
            output.writeLe32(0x04034b50L)
            output.writeLe16(20)
            output.writeLe16(entry.localFlags)
            output.writeLe16(entry.localMethod)
            output.writeLe16(0)
            output.writeLe16(0)
            output.writeLe32(crc)
            output.writeLe32(compressedSize)
            output.writeLe32(uncompressedSize)
            output.writeLe16(localNameBytes.size)
            output.writeLe16(entry.extra.size)
            output.write(localNameBytes)
            output.write(entry.extra)
            output.write(compressed)

            central.writeLe32(0x02014b50L)
            central.writeLe16(20)
            central.writeLe16(20)
            central.writeLe16(entry.flags)
            central.writeLe16(entry.method)
            central.writeLe16(0)
            central.writeLe16(0)
            central.writeLe32(crc)
            central.writeLe32(compressedSize)
            central.writeLe32(uncompressedSize)
            central.writeLe16(nameBytes.size)
            central.writeLe16(entry.extra.size)
            central.writeLe16(0)
            central.writeLe16(0)
            central.writeLe16(0)
            central.writeLe32(0L)
            central.writeLe32(localOffset)
            central.write(nameBytes)
            central.write(entry.extra)
        }
        val centralOffset = output.size().toLong()
        val centralBytes = central.toByteArray()
        output.write(centralBytes)
        val eocdOffset = output.size().toLong()
        if (eocd.zip64Locator) {
            output.writeLe32(0x07064b50L)
            output.writeLe32(0L)
            output.writeLe32(0L)
            output.writeLe32(0L)
            output.writeLe32(1L)
        }
        output.writeLe32(0x06054b50L)
        output.writeLe16(eocd.diskNumber)
        output.writeLe16(eocd.centralDisk)
        output.writeLe16(eocd.entriesOnDisk ?: entries.size)
        output.writeLe16(eocd.totalEntries ?: entries.size)
        output.writeLe32(eocd.centralSize ?: centralBytes.size.toLong())
        output.writeLe32(eocd.centralOffset ?: centralOffset)
        output.writeLe16(eocd.comment.size)
        output.write(eocd.comment)
        check(eocdOffset > 0L)
        file.writeBytes(output.toByteArray())
    }

    private fun compress(data: ByteArray, method: Int): ByteArray {
        if (method == 0) return data
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        return try {
            deflater.setInput(data)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (!deflater.finished()) {
                val count = deflater.deflate(buffer)
                if (count > 0) out.write(buffer, 0, count)
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun ByteArrayOutputStream.writeLe16(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
    }

    private fun ByteArrayOutputStream.writeLe32(value: Long) {
        for (index in 0 until 4) {
            write(((value ushr (8 * index)) and 0xFF).toInt())
        }
    }
}
