package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.data.DictionaryPackageReceiptEntity
import com.lyricautopsy.app.data.PronunciationPackEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.vocabulary.VocabularyDictionaryHeadStatus
import com.lyricautopsy.app.vocabulary.VocabularyDictionarySnapshot
import com.lyricautopsy.app.vocabulary.VocabularyHeadIdentity
import com.lyricautopsy.app.vocabulary.VocabularySenseTuple
import com.lyricautopsy.app.vocabulary.VocabularyStoredEntry
import com.lyricautopsy.app.vocabulary.buildVocabularyDictionaryPlan
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Ticket 13: pure reading of `dictionary.csv`, the 查看词典差异 content and the
 * component preselect rules of one `dictionary` or `combined` edition.
 */
class StandardResourceDictionaryTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val probe = PronunciationAudioProbe { file ->
        val bytes = file.readBytes()
        if (bytes.isEmpty() || bytes.startsWithAscii("BAD")) {
            PronunciationAudioProbeResult.Unplayable("无法解码")
        } else {
            PronunciationAudioProbeResult.Playable(1_000L + bytes.size)
        }
    }

    private fun ByteArray.startsWithAscii(prefix: String): Boolean {
        val expected = prefix.toByteArray(Charsets.US_ASCII)
        if (size < expected.size) return false
        return expected.indices.all { this[it] == expected[it] }
    }

    private fun manifest(
        packageId: String = "lyricautopsy.ja.everyday",
        version: String = "1.0.0",
        name: String = "日语日常资源",
        language: String = "ja",
        type: String = "combined",
    ): PronunciationPackManifest {
        val json = buildString {
            append("{\"formatVersion\":1")
            append(",\"packageId\":\"").append(packageId).append("\"")
            append(",\"version\":\"").append(version).append("\"")
            append(",\"name\":\"").append(name).append("\"")
            append(",\"language\":\"").append(language).append("\"")
            append(",\"type\":\"").append(type).append("\"")
            append("}")
        }
        val parsed = parseStandardManifest(json)
        assertTrue("manifest must be valid: $parsed", parsed is ManifestParseResult.Valid)
        return (parsed as ManifestParseResult.Valid).manifest
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHexLower()

    private fun dictionary(
        language: String = "ja",
        text: String = "headword,kana,meaning,pos\n残る,のこる,留下；剩下,动词\n",
    ): ResourceDictionaryParse {
        val parsed = parseResourceDictionaryTable(
            text.toByteArray(Charsets.UTF_8),
            manifest(language = language),
        )
        assertNull(parsed.fatalReason)
        return parsed
    }

    private fun zip(file: File, entries: Map<String, ByteArray>): File {
        file.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            entries.forEach { (path, bytes) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    private fun inspect(
        file: File,
        existing: ExistingInstalledPack? = null,
        dictionary: ResourceDictionaryParse?,
        plan: com.lyricautopsy.app.vocabulary.VocabularyDictionaryPlan?,
        receipt: DictionaryPackageReceiptEntity? = null,
        revision: Long = 0L,
    ): PronunciationPackPreview {
        val source = FileZipByteSource(file)
        try {
            val opened = openStandardPronunciationPack(
                source,
                StandardPronunciationZipLimits.DEFAULT,
            )
            assertTrue("expected opened archive, got $opened", opened is PronunciationPackOpenOutcome.Opened)
            val pack = (opened as PronunciationPackOpenOutcome.Opened).pack
            val inspector = StandardPronunciationPackInspector(probe)
            val outcome = inspector.inspect(
                opened = pack,
                archiveFileName = file.name,
                archivePath = file.absolutePath,
                archivePrivateBytes = 0L,
                workDir = temp.newFolder(),
                existing = existing,
                availableBytes = 10_000_000L,
                dictionary = dictionary,
                dictionaryPlan = plan,
                dictionaryReceipt = receipt,
                dictionaryRevision = revision,
            )
            assertTrue("expected preview, got $outcome", outcome is PronunciationPackInspectionOutcome.Preview)
            return (outcome as PronunciationPackInspectionOutcome.Preview).preview
        } finally {
            runCatching { source.close() }
        }
    }

    private fun snapshotOf(
        language: String,
        headword: String,
        meaning: String,
        revision: Long,
    ): VocabularyDictionarySnapshot {
        val identity = VocabularyHeadIdentity(language, headword)
        return VocabularyDictionarySnapshot(
            entries = mapOf(
                identity to VocabularyStoredEntry.of(
                    language = language,
                    normalizedForm = headword,
                    displayForm = headword,
                    senses = listOf(VocabularySenseTuple(partOfSpeech = "名词", meaning = meaning)),
                ),
            ),
            revisions = mapOf(language to revision),
        )
    }

    @Test
    fun japaneseKanaAndEnglishIpaAreInterpretedPerColumn() {
        val japanese = parseResourceDictionaryTable(
            (
                "\uFEFFheadword,kana,meaning,pos\n" +
                    "残る,のこる,留下；剩下,动词\n" +
                    "明日,あした,明天,名词\n" +
                    ",あした,没有词头,名词\n" +
                    "生,ˈnæmə,假名栏里放了 IPA,名词\n"
                ).toByteArray(Charsets.UTF_8),
            manifest(),
        )
        assertNull(japanese.fatalReason)
        assertEquals(2, japanese.validRows.size)
        assertEquals(SupportedLanguage.JAPANESE, japanese.validRows[0].language)
        assertEquals("残る", japanese.validRows[0].displayForm)
        assertEquals("のこる", japanese.validRows[0].reading)
        assertNull(japanese.validRows[0].ipa)
        assertEquals("留下；剩下", japanese.validRows[0].meaning)
        assertEquals("动词", japanese.validRows[0].partOfSpeech)
        assertEquals(2, japanese.rejected.size)
        assertEquals(4, japanese.rejected[0].sourceRowNumber)
        assertTrue(japanese.rejected[0].reason.contains("词头"))
        assertTrue(japanese.rejected[1].reason.contains("读音不兼容"))

        val english = parseResourceDictionaryTable(
            (
                "headword,ipa,meaning,pos\n" +
                    "Record,ˈrɛkɔːd,记录,名词\n" +
                    "beautiful,ˈbjuːtɪfəl,美丽的,形容词\n"
                ).toByteArray(Charsets.UTF_8),
            manifest(language = "en", packageId = "lyricautopsy.en.everyday"),
        )
        assertNull(english.fatalReason)
        assertEquals(2, english.validRows.size)
        assertEquals("record", english.validRows[0].normalizedForm)
        assertEquals("ˈrɛkɔːd", english.validRows[0].ipa)
        assertNull(english.validRows[0].reading)
    }

    @Test
    fun dictionaryTableRejectsUnusableStructureFataly() {
        val manifest = manifest()
        fun parse(text: String) = parseResourceDictionaryTable(text.toByteArray(), manifest)
        assertTrue(parse("").fatalReason!!.contains("为空"))
        assertTrue(parse("headword,kana\n").fatalReason!!.contains("没有词条行"))
        assertTrue(parse("kana,meaning\nのこる,留下\n").fatalReason!!.contains("headword"))
        assertTrue(parse("headword,unknown\n残る,x\n").fatalReason!!.contains("未知列"))
        assertTrue(parse("headword,headword\n残る,残る\n").fatalReason!!.contains("重复列"))
        assertTrue(
            parseResourceDictionaryTable(byteArrayOf(0xFF.toByte(), 0xFE.toByte()), manifest)
                .fatalReason!!.contains("UTF-8"),
        )
    }

    @Test
    fun dictionaryDiffShowsLocalAndPackageValues() {
        val rows = dictionary().validRows
        val localPlan = buildVocabularyDictionaryPlan(
            validRows = rows,
            snapshot = snapshotOf("ja", "残る", "本地释义", revision = 3L),
        )
        val diff = resourceDictionaryDiff(localPlan)
        assertEquals(1, diff.totalChanged)
        assertEquals(1, diff.updates)
        val entry = diff.entries.single()
        assertEquals("残る", entry.headword)
        assertEquals(VocabularyDictionaryHeadStatus.UPDATED, entry.status)
        assertTrue(entry.localValues.single().contains("本地释义"))
        assertTrue(entry.packageValues.single().contains("留下"))

        val additionDiff = resourceDictionaryDiff(
            buildVocabularyDictionaryPlan(rows, VocabularyDictionarySnapshot()),
        )
        assertEquals(1, additionDiff.additions)
        assertTrue(additionDiff.entries.single().localValues.isEmpty())
    }

    @Test
    fun combinedEditionPreselectsOnlyTheMissingComponent() {
        val audio = "AUDIO-1".toByteArray()
        val file = zip(
            temp.newFile("combined.zip"),
            mapOf(
                "manifest.json" to manifest().let { m ->
                    (
                        "{\"formatVersion\":1,\"packageId\":\"${m.packageId}\",\"version\":\"${m.version}\"," +
                            "\"name\":\"${m.name}\",\"language\":\"ja\",\"type\":\"combined\"}"
                        ).toByteArray()
                },
                "dictionary.csv" to "headword,kana,meaning,pos\n残る,のこる,留下；剩下,动词\n"
                    .toByteArray(),
                "pronunciation.csv" to (
                    "recording_id,headword,reading,label,audio\n" +
                        "ja-1,残る,のこる,女声,audio/ja1.mp3\n"
                    ).toByteArray(),
                "audio/ja1.mp3" to audio,
            ),
        )
        val rows = dictionary().validRows

        // Fresh install: both components are missing.
        val fresh = inspect(
            file = file,
            existing = null,
            dictionary = dictionary(),
            plan = buildVocabularyDictionaryPlan(rows, VocabularyDictionarySnapshot()),
        )
        assertEquals(ResourceComponentSelection.BOTH, fresh.defaultSelection)
        assertTrue(fresh.canConfirm(ResourceComponentSelection.BOTH, acknowledged = false))
        assertEquals("新安装", fresh.statusLabel)

        // Audio already installed identically: only the dictionary is missing.
        val root = temp.newFolder("root")
        val relativePath = "packs/ja/gen-old/rec-1.mp3"
        File(root, relativePath).apply {
            parentFile?.mkdirs()
            writeBytes(audio)
        }
        val existingPack = ExistingInstalledPack(
            pack = PronunciationPackEntity(
                packUuid = "pack-1",
                language = "ja",
                packageId = "lyricautopsy.ja.everyday",
                version = "1.0.0",
                displayName = "日语日常资源",
                enabled = true,
                priority = 0,
                generation = "gen-old",
            ),
            recordings = listOf(
                PronunciationRecordingEntity(
                    recordingUuid = "rec-1",
                    packUuid = "pack-1",
                    sourceId = "ja-1",
                    normalizedForm = "残る",
                    readingKey = "のこる",
                    label = "女声",
                    sourceOrder = 0,
                    contentSha256 = sha256(audio),
                    byteSize = audio.size.toLong(),
                    durationMs = 1_000L + audio.size,
                    relativePath = relativePath,
                ),
            ),
            rootDir = root,
        )
        val audioInstalled = inspect(
            file = file,
            existing = existingPack,
            dictionary = dictionary(),
            plan = buildVocabularyDictionaryPlan(rows, VocabularyDictionarySnapshot()),
        )
        assertEquals(ResourceComponentSelection.DICTIONARY_ONLY, audioInstalled.defaultSelection)
        assertFalse(audioInstalled.audioDefaultSelected)

        // Text applied from this edition and unchanged: nothing is missing.
        val receipt = DictionaryPackageReceiptEntity(
            language = "ja",
            packageId = "lyricautopsy.ja.everyday",
            version = "1.0.0",
            appliedRevision = 1L,
        )
        val applied = inspect(
            file = file,
            existing = existingPack,
            dictionary = dictionary(),
            plan = buildVocabularyDictionaryPlan(
                rows,
                snapshotOf("ja", "残る", "留下；剩下", revision = 1L).copy(
                    entries = mapOf(
                        VocabularyHeadIdentity("ja", "残る") to VocabularyStoredEntry.of(
                            "ja",
                            "残る",
                            "残る",
                            listOf(VocabularySenseTuple(partOfSpeech = "动词", meaning = "留下；剩下")),
                        ),
                    ),
                ),
            ),
            receipt = receipt,
            revision = 1L,
        )
        assertTrue(applied.dictionaryAppliedFromThisEdition)
        assertEquals(ResourceComponentSelection.NONE, applied.defaultSelection)
        assertTrue(applied.isIdentical)
        assertEquals("内容一致，无需更改", applied.statusLabel)

        // Local text enriched after the applied edition: unchecked + diff.
        val localChanged = inspect(
            file = file,
            existing = existingPack,
            dictionary = dictionary(),
            plan = buildVocabularyDictionaryPlan(
                rows,
                snapshotOf("ja", "残る", "本地补充释义", revision = 2L),
            ),
            receipt = receipt,
            revision = 2L,
        )
        assertTrue(localChanged.dictionaryLocalChanges)
        assertFalse(localChanged.dictionaryDefaultSelected)
        assertEquals(ResourceComponentSelection.NONE, localChanged.defaultSelection)
        val diff = resourceDictionaryDiff(localChanged.dictionaryPlan)
        assertTrue(diff.entries.single().localValues.single().contains("本地补充释义"))
    }

    @Test
    fun emptySelectionIsRejectedAndDictionaryAloneIsInstallable() {
        val dictionary = dictionary()
        val file = zip(
            temp.newFile("dictionary-only.zip"),
            mapOf(
                "manifest.json" to (
                    "{\"formatVersion\":1,\"packageId\":\"lyricautopsy.ja.everyday\",\"version\":\"1.0.0\"," +
                        "\"name\":\"日语日常词典\",\"language\":\"ja\",\"type\":\"dictionary\"}"
                    ).toByteArray(),
                "dictionary.csv" to "headword,kana,meaning,pos\n残る,のこる,留下；剩下,动词\n"
                    .toByteArray(),
            ),
        )
        val preview = inspect(
            file = file,
            existing = null,
            dictionary = dictionary,
            plan = buildVocabularyDictionaryPlan(
                dictionary.validRows,
                VocabularyDictionarySnapshot(),
            ),
        )
        assertEquals("词典", preview.manifest!!.typeLabel)
        assertEquals(0, preview.validCount)
        assertTrue(preview.dictionaryDefaultSelected)
        assertEquals(ResourceComponentSelection.DICTIONARY_ONLY, preview.defaultSelection)
        assertTrue(preview.canInstall(ResourceComponentSelection.DICTIONARY_ONLY))
        assertFalse(preview.canInstall(ResourceComponentSelection.NONE))
        assertFalse(preview.canConfirm(ResourceComponentSelection.NONE, acknowledged = true))
        assertEquals("请至少选择词典或录音中的一项", preview.selectionBlocker(ResourceComponentSelection.NONE))
        assertNull(preview.selectionBlocker(ResourceComponentSelection.DICTIONARY_ONLY))
        assertTrue(preview.canConfirm(ResourceComponentSelection.DICTIONARY_ONLY, acknowledged = false))
    }

    @Test
    fun combinedEditionKeepsValidDefinitionsWhenEveryRecordingFails() {
        val file = zip(
            temp.newFile("broken-audio.zip"),
            mapOf(
                "manifest.json" to (
                    "{\"formatVersion\":1,\"packageId\":\"lyricautopsy.ja.everyday\",\"version\":\"1.0.0\"," +
                        "\"name\":\"日语日常资源\",\"language\":\"ja\",\"type\":\"combined\"}"
                    ).toByteArray(),
                "dictionary.csv" to "headword,kana,meaning,pos\n残る,のこる,留下；剩下,动词\n"
                    .toByteArray(),
                "pronunciation.csv" to (
                    "recording_id,headword,reading,label,audio\n" +
                        "ja-1,残る,のこる,女声,audio/missing.mp3\n" +
                        "ja-2,残る,のこる,男声,audio/bad.mp3\n"
                    ).toByteArray(),
                "audio/bad.mp3" to "BAD-DATA".toByteArray(),
            ),
        )
        val dictionary = dictionary()
        val preview = inspect(
            file = file,
            existing = null,
            dictionary = dictionary,
            plan = buildVocabularyDictionaryPlan(
                dictionary.validRows,
                VocabularyDictionarySnapshot(),
            ),
        )
        assertEquals(0, preview.validCount)
        assertEquals(2, preview.rejectedCount)
        assertTrue(preview.requiresAcknowledgement(ResourceComponentSelection.AUDIO_ONLY))
        assertFalse(preview.canConfirm(ResourceComponentSelection.AUDIO_ONLY, acknowledged = false))
        assertFalse(preview.canInstall(ResourceComponentSelection.AUDIO_ONLY))
        // Definitions alone stay eligible without acknowledging a skip.
        assertTrue(preview.canConfirm(ResourceComponentSelection.DICTIONARY_ONLY, acknowledged = false))
    }

    @Test
    fun dictionaryOnlyEditionWithoutUsableTextIsRejected() {
        val file = zip(
            temp.newFile("empty-dictionary.zip"),
            mapOf(
                "manifest.json" to (
                    "{\"formatVersion\":1,\"packageId\":\"lyricautopsy.ja.empty\",\"version\":\"1.0.0\"," +
                        "\"name\":\"空词典\",\"language\":\"ja\",\"type\":\"dictionary\"}"
                    ).toByteArray(),
                "dictionary.csv" to "headword,kana,meaning,pos\n,のこる,没有词头,动词\n".toByteArray(),
            ),
        )
        val source = FileZipByteSource(file)
        try {
            val opened = openStandardPronunciationPack(
                source,
                StandardPronunciationZipLimits.DEFAULT,
            )
            assertTrue(opened is PronunciationPackOpenOutcome.Opened)
            val pack = (opened as PronunciationPackOpenOutcome.Opened).pack
            val outcome = StandardPronunciationPackInspector(probe).inspect(
                opened = pack,
                archiveFileName = file.name,
                archivePath = file.absolutePath,
                archivePrivateBytes = 0L,
                workDir = temp.newFolder(),
                existing = null,
                availableBytes = 1_000_000L,
            )
            assertTrue(outcome is PronunciationPackInspectionOutcome.Rejected)
            assertEquals(
                "没有可用的词典词条",
                (outcome as PronunciationPackInspectionOutcome.Rejected).reason,
            )
        } finally {
            runCatching { source.close() }
        }
    }
}
