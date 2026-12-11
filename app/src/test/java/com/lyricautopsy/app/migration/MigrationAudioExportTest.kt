package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.usercontent.JsonException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * T16.7 — optional audio packing and the relinking information beside it.
 *
 * Pure Kotlin: no Android, no Room, no files. The reader is a fake, which is
 * exactly what lets AC1 be proven the strongest way possible: the metadata-only
 * path is driven through a reader whose every method throws, so a single hidden
 * size query or open would fail the test.
 */
class MigrationAudioExportTest {
    // -----------------------------------------------------------------
    // AC1 — metadata-only mode does not copy audio
    // -----------------------------------------------------------------

    @Test
    fun `AC1 metadata only never touches the audio reader and writes an empty section`() = runBlocking {
        val packager = MigrationAudioPackager(
            source = FakeAudioSource(
                listOf(
                    candidate(TRACK_A, LOCATOR_A),
                    candidate(TRACK_B, LOCATOR_B),
                ),
            ),
            reader = ThrowingAudioReader,
        )

        val estimate = packager.estimate(MigrationMediaPolicy.METADATA_ONLY)
        assertFalse(estimate.copiesAudio)
        assertEquals(2, estimate.candidateCount)
        assertEquals(0, estimate.fileCount)
        assertEquals(0L, estimate.totalBytes)
        assertEquals(0, estimate.unknownSizeCount)
        assertTrue(estimate.describe(), estimate.describe().contains("不会复制音频"))
        assertFalse(estimate.describe(), estimate.describe().contains("MB"))

        val collection = packager.collect(MigrationMediaPolicy.METADATA_ONLY)
        assertEquals(emptyList<ExportedAudioFile>(), collection.entries)
        assertEquals(emptyList<IncludedAudio>(), collection.included)
        assertEquals(0L, collection.estimate.totalBytes)
        assertEquals(
            "[]",
            MigrationAudioExport.sectionsOf(collection.entries)
                .getValue(MigrationSections.AUDIO_FILES),
        )
    }

    @Test
    fun `AC1 a metadata only package stays plain json and is read verbatim`() = runBlocking {
        val packager = MigrationAudioPackager(
            source = FakeAudioSource(listOf(candidate(TRACK_A, LOCATOR_A))),
            reader = ThrowingAudioReader,
        )
        val collection = packager.collect(MigrationMediaPolicy.METADATA_ONLY)
        val manifestText = "{\"manifest\":{},\"sections\":{}}"

        // T16.1's contract: the metadata-only package is a single JSON text.
        val bytes = manifestText.toByteArray(Charsets.UTF_8)
        assertEquals(manifestText, MigrationPackageContainer.readManifest(ByteArrayInputStream(bytes)))
        assertEquals(
            emptyList<String>(),
            MigrationPackageContainer.listEntryNames(ByteArrayInputStream(bytes)),
        )
        assertEquals(emptyList<IncludedAudio>(), collection.included)
    }

    // -----------------------------------------------------------------
    // AC2 — audio mode stores files, source and relinking information
    // -----------------------------------------------------------------

    @Test
    fun `AC2 included audio is packed byte for byte with source and relinking information`() = runBlocking {
        val firstBytes = bytesOf("audio of the first source")
        val secondBytes = bytesOf("audio of the second source of the same song")
        val reader = FakeAudioReader(
            files = mutableMapOf(LOCATOR_A to firstBytes, LOCATOR_B to secondBytes),
            displayNames = mapOf(
                LOCATOR_A to "Midnight Static.mp3",
                LOCATOR_B to "Midnight Static (live).flac",
            ),
        )
        val packager = MigrationAudioPackager(
            source = FakeAudioSource(
                listOf(
                    candidate(TRACK_A, LOCATOR_A),
                    candidate(TRACK_A, LOCATOR_B),
                ),
            ),
            reader = reader,
        )

        val collection = packager.collect(MigrationMediaPolicy.WITH_AUDIO)

        // One track, two sources: the second entry name is de-duplicated, and
        // the extension comes from the display name, never the whole name.
        assertEquals(
            listOf("audio/$TRACK_A.mp3", "audio/$TRACK_A-2.flac"),
            collection.entries.map { it.entryName },
        )
        collection.entries.forEachIndexed { index, entry ->
            assertEquals(MigrationAudioExport.INCLUDED, entry.status)
            assertNull(entry.reason)
            assertEquals(TRACK_A, entry.trackUuid)
            assertEquals(MediaSourceKind.LOCAL_FILE.storageKey, entry.sourceKind)
            // The source is recorded with the same non-portable labels as the
            // track section, so a reader knows relinking is required.
            assertFalse(entry.sourceLocator.portable)
            assertTrue(entry.sourceLocator.relinkRequired)
            assertEquals(MigrationTrackExport.RELOCATE_NOTE, entry.sourceLocator.note)
            assertEquals(
                MigrationTrackExport.LOCAL_CONTENT_URI_KIND,
                entry.sourceLocator.locatorKind,
            )
            val expectedBytes = if (index == 0) firstBytes else secondBytes
            assertEquals(expectedBytes.size.toLong(), entry.byteSize)
            assertEquals(sha256(expectedBytes), entry.sha256)
        }
        assertEquals(LOCATOR_A, collection.entries.first().sourceLocator.value)
        assertEquals("Midnight Static.mp3", collection.entries.first().originalFileName)

        val manifestText = "{\"manifest\":{},\"sections\":{}}"
        val copies = mutableMapOf<String, ByteArray>()
        val progress = mutableListOf<Pair<Long, Long>>()
        packager.copyIncluded(
            collection = collection,
            sink = { entryName, bytes -> copies[entryName] = bytes },
            onProgress = { copied, total -> progress += copied to total },
        )
        val totalBytes = (firstBytes.size + secondBytes.size).toLong()
        assertEquals(2, progress.size)
        assertEquals(totalBytes to totalBytes, progress.last())

        val zipBytes = ByteArrayOutputStream().use { output ->
            MigrationPackageContainer.write(
                output = output,
                manifestText = manifestText,
                audio = collection.included.map { it.entryName to copies.getValue(it.entryName) },
            )
            output.toByteArray()
        }

        // The manifest inside the archive is the same JSON text, unchanged.
        assertEquals(
            manifestText,
            MigrationPackageContainer.readManifest(ByteArrayInputStream(zipBytes)),
        )
        assertEquals(
            listOf(MigrationPackageContainer.MANIFEST_ENTRY, "audio/$TRACK_A-2.flac", "audio/$TRACK_A.mp3"),
            MigrationPackageContainer.listEntryNames(ByteArrayInputStream(zipBytes)),
        )
        assertArrayEquals(firstBytes, entryBytes(zipBytes, "audio/$TRACK_A.mp3"))
        assertArrayEquals(secondBytes, entryBytes(zipBytes, "audio/$TRACK_A-2.flac"))

        // And the same input always produces the same archive bytes.
        val rewritten = ByteArrayOutputStream().use { output ->
            MigrationPackageContainer.write(
                output = output,
                manifestText = manifestText,
                audio = collection.included.map { it.entryName to copies.getValue(it.entryName) },
            )
            output.toByteArray()
        }
        assertArrayEquals(zipBytes, rewritten)
    }

    @Test
    fun `AC2 the audio section has the exact expected text and key order`() {
        val file = ExportedAudioFile(
            trackUuid = TRACK_A,
            sourceLocator = MigrationTrackExport.exportedLocator(LOCATOR_A),
            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
            originalFileName = "Midnight Static.mp3",
            entryName = "audio/$TRACK_A.mp3",
            byteSize = 12_345L,
            sha256 = DIGEST,
            status = MigrationAudioExport.INCLUDED,
            reason = null,
        )
        val expected = "[{\"trackUuid\":\"$TRACK_A\"," +
            "\"sourceKind\":\"${MediaSourceKind.LOCAL_FILE.storageKey}\"," +
            "\"sourceLocator\":{\"value\":\"$LOCATOR_A\"," +
            "\"locatorKind\":\"${MigrationTrackExport.LOCAL_CONTENT_URI_KIND}\"," +
            "\"portable\":false,\"relinkRequired\":true," +
            "\"note\":\"${MigrationTrackExport.RELOCATE_NOTE}\"}," +
            "\"originalFileName\":\"Midnight Static.mp3\"," +
            "\"entryName\":\"audio/$TRACK_A.mp3\",\"byteSize\":12345," +
            "\"sha256\":\"$DIGEST\",\"status\":\"INCLUDED\",\"reason\":null}]"

        assertEquals(expected, MigrationAudioExport.encodeAudioFiles(listOf(file)))
        assertEquals(
            listOf(file),
            MigrationAudioExport.decodeSection(
                mapOf(MigrationSections.AUDIO_FILES to expected),
            ),
        )
    }

    @Test
    fun `AC2 every entry survives an encode decode round trip in a stable order`() {
        val included = audioFile("audio/$TRACK_A.mp3", TRACK_A, MigrationAudioExport.INCLUDED)
        val missing = audioFile(
            entryName = null,
            trackUuid = TRACK_B,
            status = MigrationAudioExport.MISSING,
            reason = "音频文件已不存在或无法访问，未打包",
        )
        val uncopyable = audioFile(
            entryName = null,
            trackUuid = TRACK_A,
            status = MigrationAudioExport.UNCOPYABLE,
            reason = "音频文件为 0 字节，未打包",
        )

        val encoded = MigrationAudioExport.encodeAudioFiles(listOf(uncopyable, missing, included))
        // Deterministic order: track, then entry name (nulls first), then status.
        assertEquals(
            listOf(uncopyable, included, missing),
            MigrationAudioExport.decodeSection(
                mapOf(MigrationSections.AUDIO_FILES to encoded),
            ),
        )
        // Re-encoding the decoded rows is byte-identical.
        assertEquals(
            encoded,
            MigrationAudioExport.encodeAudioFiles(
                MigrationAudioExport.decodeAudioFiles(encoded),
            ),
        )
    }

    // -----------------------------------------------------------------
    // AC3 — the estimated size is visible
    // -----------------------------------------------------------------

    @Test
    fun `AC3 the estimate reports counts bytes and unknown sizes without opening files`() = runBlocking {
        val reader = FakeAudioReader(
            files = mutableMapOf(
                LOCATOR_A to ByteArray(1_500_000),
                LOCATOR_B to ByteArray(500_000),
            ),
            missing = setOf(LOCATOR_MISSING),
        )
        val estimate = MigrationAudioPackager(
            source = FakeAudioSource(
                listOf(
                    candidate(TRACK_A, LOCATOR_A),
                    candidate(TRACK_B, LOCATOR_B),
                    candidate(TRACK_C, LOCATOR_MISSING),
                ),
            ),
            reader = reader,
        ).estimate(MigrationMediaPolicy.WITH_AUDIO)

        assertTrue(estimate.copiesAudio)
        assertEquals(3, estimate.candidateCount)
        assertEquals(2, estimate.fileCount)
        assertEquals(2_000_000L, estimate.totalBytes)
        assertEquals(1, estimate.unknownSizeCount)
        assertEquals("估算体积不得打开音频文件", 0, reader.openCalls)

        val text = estimate.describe()
        assertTrue(text, text.contains("1.9 MB"))
        assertTrue(text, text.contains("未获取到大小"))
        assertTrue(text, text.contains("relink"))
    }

    @Test
    fun `AC3 a negative reported size counts as unknown instead of shrinking the estimate`() = runBlocking {
        val estimate = MigrationAudioPackager(
            source = FakeAudioSource(
                listOf(
                    candidate(TRACK_A, LOCATOR_A),
                    candidate(TRACK_B, LOCATOR_B),
                ),
            ),
            reader = FakeAudioReader(
                files = mutableMapOf(LOCATOR_A to ByteArray(2_048)),
                negativeSizes = setOf(LOCATOR_B),
            ),
        ).estimate(MigrationMediaPolicy.WITH_AUDIO)

        assertEquals(1, estimate.fileCount)
        assertEquals(2_048L, estimate.totalBytes)
        assertEquals(1, estimate.unknownSizeCount)
        assertTrue(estimate.describe(), estimate.describe().contains("2.0 KB"))
    }

    // -----------------------------------------------------------------
    // AC4 — missing or uncopyable audio is recorded
    // -----------------------------------------------------------------

    @Test
    fun `AC4 missing and unreadable audio are recorded while the rest still exports`() = runBlocking {
        val goodBytes = bytesOf("the only readable source")
        val collection = MigrationAudioPackager(
            source = FakeAudioSource(
                listOf(
                    candidate(TRACK_A, LOCATOR_A),
                    candidate(TRACK_B, LOCATOR_MISSING),
                    candidate(TRACK_C, LOCATOR_FAILING),
                ),
            ),
            reader = FakeAudioReader(
                files = mutableMapOf(LOCATOR_A to goodBytes),
                displayNames = mapOf(LOCATOR_A to "readable.mp3"),
                missing = setOf(LOCATOR_MISSING),
                failing = setOf(LOCATOR_FAILING),
            ),
        ).collect(MigrationMediaPolicy.WITH_AUDIO)

        assertEquals(3, collection.entries.size)
        val missing = collection.entries.single { it.trackUuid == TRACK_B }
        assertEquals(MigrationAudioExport.MISSING, missing.status)
        assertNull(missing.entryName)
        assertNull(missing.sha256)
        assertEquals(0L, missing.byteSize)
        assertTrue(missing.reason.orEmpty(), missing.reason.orEmpty().contains("不存在"))
        assertFalse(missing.sourceLocator.portable)

        val uncopyable = collection.entries.single { it.trackUuid == TRACK_C }
        assertEquals(MigrationAudioExport.UNCOPYABLE, uncopyable.status)
        assertNull(uncopyable.entryName)
        assertNull(uncopyable.sha256)
        assertEquals(0L, uncopyable.byteSize)
        assertTrue(uncopyable.reason.orEmpty(), uncopyable.reason.orEmpty().contains("权限"))

        val included = collection.entries.single { it.trackUuid == TRACK_A }
        assertEquals(MigrationAudioExport.INCLUDED, included.status)
        assertEquals("audio/$TRACK_A.mp3", included.entryName)

        assertEquals(1, collection.included.size)
        assertEquals(1, collection.estimate.fileCount)
        assertEquals(goodBytes.size.toLong(), collection.estimate.totalBytes)

        // The record of what was left out survives the package round trip.
        val decoded = MigrationAudioExport.decodeSection(
            MigrationAudioExport.sectionsOf(collection.entries),
        )
        assertEquals(
            listOf(
                MigrationAudioExport.INCLUDED,
                MigrationAudioExport.MISSING,
                MigrationAudioExport.UNCOPYABLE,
            ),
            decoded.map { it.status },
        )
        assertEquals(
            listOf(TRACK_A, TRACK_B, TRACK_C),
            decoded.map { it.trackUuid },
        )
        assertTrue(decoded[1].reason.orEmpty().isNotBlank())
        assertTrue(decoded[2].reason.orEmpty().isNotBlank())
    }

    @Test
    fun `AC4 an empty file is uncopyable instead of an included zero byte entry`() = runBlocking {
        val collection = MigrationAudioPackager(
            source = FakeAudioSource(listOf(candidate(TRACK_A, LOCATOR_A))),
            reader = FakeAudioReader(files = mutableMapOf(LOCATOR_A to ByteArray(0))),
        ).collect(MigrationMediaPolicy.WITH_AUDIO)

        val entry = collection.entries.single()
        assertEquals(MigrationAudioExport.UNCOPYABLE, entry.status)
        assertNull(entry.entryName)
        assertEquals(0L, entry.byteSize)
        assertTrue(entry.reason.orEmpty().contains("0 字节"))
        assertEquals(emptyList<IncludedAudio>(), collection.included)
    }

    // -----------------------------------------------------------------
    // Section rules: forged entries are refused by name
    // -----------------------------------------------------------------

    @Test
    fun `an INCLUDED entry without a file is rejected`() {
        val text = MigrationAudioExport.encodeAudioFiles(
            listOf(audioFile("audio/$TRACK_A.mp3", TRACK_A, MigrationAudioExport.INCLUDED).copy(
                entryName = null,
                byteSize = 0L,
                sha256 = null,
            )),
        )

        val failure = assertThrows(JsonException::class.java) { decode(text) }
        assertTrue(failure.message.orEmpty().contains("entryName"))
        assertTrue(failure.message.orEmpty().contains("audio/"))
    }

    @Test
    fun `an INCLUDED entry with a forged digest or zero size is rejected`() {
        val badDigest = MigrationAudioExport.encodeAudioFiles(
            listOf(
                audioFile("audio/$TRACK_A.mp3", TRACK_A, MigrationAudioExport.INCLUDED)
                    .copy(sha256 = "abc"),
            ),
        )
        assertTrue(
            assertThrows(JsonException::class.java) { decode(badDigest) }
                .message.orEmpty().contains("sha256"),
        )

        val upperCaseDigest = MigrationAudioExport.encodeAudioFiles(
            listOf(
                audioFile("audio/$TRACK_A.mp3", TRACK_A, MigrationAudioExport.INCLUDED)
                    .copy(sha256 = DIGEST.uppercase()),
            ),
        )
        assertTrue(
            assertThrows(JsonException::class.java) { decode(upperCaseDigest) }
                .message.orEmpty().contains("sha256"),
        )

        val zeroSize = MigrationAudioExport.encodeAudioFiles(
            listOf(
                audioFile("audio/$TRACK_A.mp3", TRACK_A, MigrationAudioExport.INCLUDED)
                    .copy(byteSize = 0L),
            ),
        )
        assertTrue(
            assertThrows(JsonException::class.java) { decode(zeroSize) }
                .message.orEmpty().contains("byteSize"),
        )
    }

    @Test
    fun `an INCLUDED entry that also carries a failure reason is rejected`() {
        val text = MigrationAudioExport.encodeAudioFiles(
            listOf(
                audioFile("audio/$TRACK_A.mp3", TRACK_A, MigrationAudioExport.INCLUDED)
                    .copy(reason = "其实是缺失"),
            ),
        )

        val failure = assertThrows(JsonException::class.java) { decode(text) }
        assertTrue(failure.message.orEmpty().contains("reason"))
    }

    @Test
    fun `a MISSING entry that claims a file is rejected`() {
        val text = MigrationAudioExport.encodeAudioFiles(
            listOf(
                audioFile(null, TRACK_A, MigrationAudioExport.MISSING, reason = "已不存在").copy(
                    entryName = "audio/$TRACK_A.mp3",
                    sha256 = DIGEST,
                    byteSize = 10L,
                ),
            ),
        )

        val failure = assertThrows(JsonException::class.java) { decode(text) }
        assertTrue(failure.message.orEmpty().contains("不得带 entryName"))
    }

    @Test
    fun `a missing failure reason is rejected for an unpacked entry`() {
        listOf(MigrationAudioExport.MISSING, MigrationAudioExport.UNCOPYABLE).forEach { status ->
            val text = MigrationAudioExport.encodeAudioFiles(
                listOf(audioFile(null, TRACK_A, status, reason = null)),
            )
            val failure = assertThrows(JsonException::class.java) { decode(text) }
            assertTrue("$status 必须说明原因：${failure.message}", failure.message.orEmpty().contains("原因"))
        }
    }

    @Test
    fun `a path escaping entry name is rejected`() {
        listOf(
            "audio/../$TRACK_A.mp3",
            "/audio/$TRACK_A.mp3",
            "audio/../../etc/passwd",
        ).forEach { forged ->
            val text = MigrationAudioExport.encodeAudioFiles(
                listOf(audioFile(forged, TRACK_A, MigrationAudioExport.INCLUDED)),
            )
            val failure = assertThrows(JsonException::class.java) { decode(text) }
            assertTrue(
                "非法 entryName 必须被拒绝：$forged -> ${failure.message}",
                failure.message.orEmpty().contains("entryName"),
            )
        }
    }

    @Test
    fun `a duplicated entry name for one track is rejected`() {
        val entry = audioFile("audio/$TRACK_A.mp3", TRACK_A, MigrationAudioExport.INCLUDED)
        val text = MigrationAudioExport.encodeAudioFiles(listOf(entry, entry.copy(sha256 = DIGEST)))

        val failure = assertThrows(JsonException::class.java) { decode(text) }
        assertTrue(failure.message.orEmpty().contains("重复"))
        assertTrue(failure.message.orEmpty().contains("audio/$TRACK_A.mp3"))
    }

    @Test
    fun `a duplicated entry name across two tracks is rejected`() {
        // ZIP entry names are unique inside one archive, so a name shared by two
        // songs is refused while the section is still being validated.
        val sharedName = "audio/shared.mp3"
        val text = MigrationAudioExport.encodeAudioFiles(
            listOf(
                audioFile(sharedName, TRACK_A, MigrationAudioExport.INCLUDED),
                audioFile(sharedName, TRACK_B, MigrationAudioExport.INCLUDED),
            ),
        )

        val failure = assertThrows(JsonException::class.java) { decode(text) }
        assertTrue(failure.message.orEmpty().contains("重复"))
        assertTrue(failure.message.orEmpty().contains(sharedName))
    }

    @Test
    fun `an audio locator declared portable is rejected`() {
        val text = MigrationAudioExport.encodeAudioFiles(
            listOf(
                audioFile("audio/$TRACK_A.mp3", TRACK_A, MigrationAudioExport.INCLUDED).copy(
                    sourceLocator = ExportedLocator(
                        value = LOCATOR_A,
                        locatorKind = MigrationTrackExport.LOCAL_CONTENT_URI_KIND,
                        portable = true,
                        relinkRequired = false,
                        note = "x",
                    ),
                ),
            ),
        )

        val failure = assertThrows(JsonException::class.java) { decode(text) }
        assertTrue(failure.message.orEmpty().contains("可移植"))
    }

    @Test
    fun `a restored audio locator is non-portable with the kind re-derived and the note kept`() {
        val text = MigrationAudioExport.encodeAudioFiles(
            listOf(
                audioFile("audio/$TRACK_A.mp3", TRACK_A, MigrationAudioExport.INCLUDED).copy(
                    sourceLocator = ExportedLocator(
                        value = LOCATOR_A,
                        // A written kind that disagrees with the value must not
                        // survive the read: the value decides the kind.
                        locatorKind = MigrationTrackExport.LOCAL_FILE_URI_KIND,
                        portable = false,
                        relinkRequired = true,
                        note = "导出时的说明",
                    ),
                ),
            ),
        )

        val restored = decode(text).single().sourceLocator
        assertEquals(MigrationTrackExport.LOCAL_CONTENT_URI_KIND, restored.locatorKind)
        assertFalse(restored.portable)
        assertTrue(restored.relinkRequired)
        assertEquals("导出时的说明", restored.note)
    }

    @Test
    fun `an unknown status or a blank track is rejected`() {
        val unknownStatus = MigrationAudioExport.encodeAudioFiles(
            listOf(
                audioFile("audio/$TRACK_A.mp3", TRACK_A, MigrationAudioExport.INCLUDED)
                    .copy(status = "MAYBE"),
            ),
        )
        assertTrue(
            assertThrows(JsonException::class.java) { decode(unknownStatus) }
                .message.orEmpty().contains("status"),
        )

        val blankTrack = MigrationAudioExport.encodeAudioFiles(
            listOf(
                audioFile("audio/$TRACK_A.mp3", " ", MigrationAudioExport.INCLUDED),
            ),
        )
        assertTrue(
            assertThrows(JsonException::class.java) { decode(blankTrack) }
                .message.orEmpty().contains("trackUuid"),
        )
    }

    @Test
    fun `a missing or non array audio section is rejected by name`() {
        val missing = assertThrows(JsonException::class.java) {
            MigrationAudioExport.decodeSection(emptyMap())
        }
        assertTrue(missing.message.orEmpty().contains(MigrationSections.AUDIO_FILES))

        val notArray = assertThrows(JsonException::class.java) {
            MigrationAudioExport.decodeSection(
                mapOf(MigrationSections.AUDIO_FILES to "{\"files\":[]}"),
            )
        }
        assertTrue(notArray.message.orEmpty().contains(MigrationSections.AUDIO_FILES))
        assertTrue(notArray.message.orEmpty().contains("JSON 数组"))
    }

    @Test
    fun `a mistyped field is rejected by name instead of defaulted`() {
        val text = MigrationAudioExport.encodeAudioFiles(
            listOf(audioFile("audio/$TRACK_A.mp3", TRACK_A, MigrationAudioExport.INCLUDED)),
        ).replace("\"byteSize\":7", "\"byteSize\":\"seven\"")

        val failure = assertThrows(JsonException::class.java) {
            MigrationAudioExport.decodeAudioFiles(text)
        }
        assertTrue(failure.message.orEmpty().contains("byteSize"))
        assertTrue(failure.message.orEmpty().contains("整数"))
    }

    // -----------------------------------------------------------------
    // Copy: the archive never receives a half-described entry
    // -----------------------------------------------------------------

    @Test
    fun `copyIncluded refuses a file whose bytes changed after collect`() = runBlocking {
        val reader = FakeAudioReader(files = mutableMapOf(LOCATOR_A to bytesOf("original bytes")))
        val packager = MigrationAudioPackager(
            source = FakeAudioSource(listOf(candidate(TRACK_A, LOCATOR_A))),
            reader = reader,
        )
        val collection = packager.collect(MigrationMediaPolicy.WITH_AUDIO)
        reader.replace(LOCATOR_A, bytesOf("changed after the digest was taken"))

        val failure = try {
            packager.copyIncluded(collection, sink = { _, _ -> })
            null
        } catch (exception: MigrationAudioCopyException) {
            exception
        }
        assertTrue("字节变化必须中止复制，否则包与段描述不符", failure != null)
        val entryName = collection.included.single().entryName
        assertTrue(failure!!.message.orEmpty().contains(entryName))
        assertTrue(failure.message.orEmpty().contains("变化"))
    }

    @Test
    fun `copyIncluded refuses a file that vanished after collect`() = runBlocking {
        val reader = FakeAudioReader(files = mutableMapOf(LOCATOR_A to bytesOf("original bytes")))
        val packager = MigrationAudioPackager(
            source = FakeAudioSource(listOf(candidate(TRACK_A, LOCATOR_A))),
            reader = reader,
        )
        val collection = packager.collect(MigrationMediaPolicy.WITH_AUDIO)
        reader.remove(LOCATOR_A)

        val failure = try {
            packager.copyIncluded(collection, sink = { _, _ -> })
            null
        } catch (exception: MigrationAudioCopyException) {
            exception
        }
        assertTrue(failure != null)
        assertTrue(failure!!.message.orEmpty().contains("不存在"))
    }

    // -----------------------------------------------------------------
    // Container: ZIP and the T16.1 plain-text package
    // -----------------------------------------------------------------

    @Test
    fun `the container reads a plain json package verbatim`() {
        val text = "{\"manifest\":{\"format\":\"$MIGRATION_PACKAGE_FORMAT\"},\"sections\":{}}"
        val input = ByteArrayInputStream(text.toByteArray(Charsets.UTF_8))

        assertEquals(text, MigrationPackageContainer.readManifest(input))
        assertEquals(
            emptyList<String>(),
            MigrationPackageContainer.listEntryNames(
                ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)),
            ),
        )
    }

    @Test
    fun `a zip without a manifest or with two manifests is rejected`() {
        val withoutManifest = zipOf("audio/$TRACK_A.mp3" to bytesOf("x"))
        val missing = assertThrows(MigrationContainerException::class.java) {
            MigrationPackageContainer.readManifest(ByteArrayInputStream(withoutManifest))
        }
        assertTrue(missing.message.orEmpty().contains(MigrationPackageContainer.MANIFEST_ENTRY))

        val twoManifests = rawZipOf(
            MigrationPackageContainer.MANIFEST_ENTRY to bytesOf("{}"),
            MigrationPackageContainer.MANIFEST_ENTRY to bytesOf("[]"),
        )
        val duplicated = assertThrows(MigrationContainerException::class.java) {
            MigrationPackageContainer.readManifest(ByteArrayInputStream(twoManifests))
        }
        assertTrue(duplicated.message.orEmpty().contains("多个"))
    }

    @Test
    fun `a zip entry that escapes the archive is rejected`() {
        listOf("../outside.mp3", "/absolute.mp3", "audio\\..\\outside.mp3").forEach { forged ->
            val bytes = zipOf(MigrationPackageContainer.MANIFEST_ENTRY to bytesOf("{}"), forged to bytesOf("x"))
            val failure = assertThrows(MigrationContainerException::class.java) {
                MigrationPackageContainer.readManifest(ByteArrayInputStream(bytes))
            }
            assertTrue("非法条目名必须被拒绝：$forged -> ${failure.message}", failure.message.orEmpty().contains("条目名"))
        }
    }

    @Test
    fun `the container refuses to write an audio entry named like the manifest`() {
        val failure = assertThrows(MigrationContainerException::class.java) {
            MigrationPackageContainer.write(
                output = ByteArrayOutputStream(),
                manifestText = "{}",
                audio = listOf(MigrationPackageContainer.MANIFEST_ENTRY to bytesOf("x")),
            )
        }
        assertTrue(failure.message.orEmpty().contains(MigrationPackageContainer.MANIFEST_ENTRY))

        val duplicated = assertThrows(MigrationContainerException::class.java) {
            MigrationPackageContainer.write(
                output = ByteArrayOutputStream(),
                manifestText = "{}",
                audio = listOf(
                    "audio/a.mp3" to bytesOf("x"),
                    "audio/a.mp3" to bytesOf("y"),
                ),
            )
        }
        assertTrue(duplicated.message.orEmpty().contains("重复"))
    }

    // -----------------------------------------------------------------
    // Fixtures
    // -----------------------------------------------------------------

    private fun decode(text: String): List<ExportedAudioFile> =
        MigrationAudioExport.decodeSection(mapOf(MigrationSections.AUDIO_FILES to text))

    private companion object {
        const val TRACK_A = "track-a"
        const val TRACK_B = "track-b"
        const val TRACK_C = "track-c"
        const val LOCATOR_A = "content://media/external/audio/media/1"
        const val LOCATOR_B = "content://media/external/audio/media/2"
        const val LOCATOR_MISSING = "content://media/external/audio/media/3"
        const val LOCATOR_FAILING = "content://media/external/audio/media/4"
        const val DIGEST = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

        fun candidate(trackUuid: String, locator: String) = ExportedAudioCandidate(
            trackExternalUuid = trackUuid,
            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
            locator = locator,
            healthState = MediaHealthState.HEALTHY.storageKey,
            permissionState = "persisted",
        )

        fun audioFile(
            entryName: String?,
            trackUuid: String,
            status: String,
            reason: String? = null,
        ) = ExportedAudioFile(
            trackUuid = trackUuid,
            sourceLocator = MigrationTrackExport.exportedLocator(LOCATOR_A),
            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
            originalFileName = "song.mp3",
            entryName = entryName,
            byteSize = if (status == MigrationAudioExport.INCLUDED) 7L else 0L,
            sha256 = if (status == MigrationAudioExport.INCLUDED) DIGEST else null,
            status = status,
            reason = reason,
        )

        fun bytesOf(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

        fun sha256(bytes: ByteArray): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            val hex = "0123456789abcdef"
            return buildString(digest.size * 2) {
                digest.forEach { byte ->
                    val value = byte.toInt() and 0xFF
                    append(hex[value ushr 4])
                    append(hex[value and 0x0F])
                }
            }
        }

        /** A raw archive built by hand, so the reader is tested against foreign input. */
        fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray =
            ByteArrayOutputStream().use { output ->
                ZipOutputStream(output).use { zip ->
                    entries.forEach { (name, bytes) ->
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(bytes)
                        zip.closeEntry()
                    }
                }
                output.toByteArray()
            }

        /**
         * A stored-only archive with local headers and no central directory.
         *
         * `ZipOutputStream` itself refuses duplicate names, so a tampered archive
         * holding two manifests cannot be produced with it; writing the local
         * headers directly reproduces what a hand-edited file looks like.
         */
        fun rawZipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
            val output = ByteArrayOutputStream()

            // ZIP numeric fields are little-endian, so they are written byte by
            // byte; DataOutputStream's big-endian helpers would produce garbage.
            fun writeInt(value: Int) {
                output.write(
                    byteArrayOf(
                        value.toByte(),
                        (value ushr 8).toByte(),
                        (value ushr 16).toByte(),
                        (value ushr 24).toByte(),
                    ),
                )
            }

            fun writeShort(value: Int) {
                output.write(byteArrayOf(value.toByte(), (value ushr 8).toByte()))
            }

            entries.forEach { (name, bytes) ->
                val nameBytes = name.toByteArray(Charsets.UTF_8)
                val crc = java.util.zip.CRC32().apply { update(bytes) }.value
                writeInt(0x04034b50) // local file header signature
                writeShort(20) // version needed
                writeShort(0) // general purpose flags
                writeShort(0) // method: stored
                writeShort(0) // last mod time
                writeShort(0x21) // last mod date (1980-01-01)
                writeInt(crc.toInt())
                writeInt(bytes.size)
                writeInt(bytes.size)
                writeShort(nameBytes.size)
                writeShort(0) // extra field length
                output.write(nameBytes)
                output.write(bytes)
            }
            return output.toByteArray()
        }

        fun entryBytes(zipBytes: ByteArray, name: String): ByteArray {
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.name == name) return zip.readBytes()
                }
            }
            throw AssertionError("压缩包内缺少条目 $name")
        }
    }

    /** AC1's strongest proof: any read at all fails the test. */
    private object ThrowingAudioReader : MigrationAudioReader {
        override fun displayName(locator: String): String? =
            throw AssertionError("仅元数据导出不得询问音频文件名")

        override fun byteSize(locator: String): Long? =
            throw AssertionError("仅元数据导出不得读取音频大小")

        override fun open(locator: String): InputStream =
            throw AssertionError("仅元数据导出不得打开音频文件")
    }

    private class FakeAudioSource(
        private val candidates: List<ExportedAudioCandidate>,
    ) : MigrationAudioExportSource {
        override suspend fun candidates(): List<ExportedAudioCandidate> = candidates
    }

    private class FakeAudioReader(
        private val files: MutableMap<String, ByteArray>,
        private val displayNames: Map<String, String> = emptyMap(),
        private val missing: Set<String> = emptySet(),
        private val failing: Set<String> = emptySet(),
        private val negativeSizes: Set<String> = emptySet(),
    ) : MigrationAudioReader {
        var openCalls = 0
            private set

        override fun displayName(locator: String): String? = displayNames[locator]

        override fun byteSize(locator: String): Long? = when {
            locator in negativeSizes -> -1L
            locator in missing || locator in failing -> null
            else -> files[locator]?.size?.toLong()
        }

        override fun open(locator: String): InputStream? {
            openCalls++
            if (locator in failing) throw IOException("读取权限已失效")
            if (locator in missing) return null
            return files[locator]?.let { ByteArrayInputStream(it) }
        }

        fun replace(locator: String, bytes: ByteArray) {
            files[locator] = bytes
        }

        fun remove(locator: String) {
            files.remove(locator)
        }
    }
}
