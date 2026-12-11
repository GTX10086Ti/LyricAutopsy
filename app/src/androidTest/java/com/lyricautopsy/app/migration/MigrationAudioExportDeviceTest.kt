package com.lyricautopsy.app.migration

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * T16.7 end-to-end against real Room: two songs, two media sources for one of
 * them, and one source each that no longer resolves / cannot be read.
 *
 * The reader is a fake on purpose — a content provider cannot be made to hold
 * test bytes without shipping an audio asset, and the reader is the only Android
 * seam this ticket adds. Everything around it is production code: the read-only
 * DAO, the aggregation, the section codec and the ZIP container.
 */
@RunWith(AndroidJUnit4::class)
class MigrationAudioExportDeviceTest {
    private lateinit var database: LyricAutopsyDatabase

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun audioExportCoversEveryAcceptanceCriterionWithoutWritingToAnyTable() = runBlocking {
        val trackAId = seedTrack(TRACK_A_UUID, "Midnight Static", CREATED_AT)
        val trackBId = seedTrack(TRACK_B_UUID, "Second Wind", CREATED_AT + 1)
        // Inserted out of locator order on purpose: the export must not depend on
        // insertion order, and the two sources of one song must be distinguishable.
        seedSource(trackAId, LOCATOR_A2, createdAt = CREATED_AT + 3)
        seedSource(trackBId, LOCATOR_MISSING, createdAt = CREATED_AT + 4)
        seedSource(trackAId, LOCATOR_A, createdAt = CREATED_AT + 2)
        seedSource(trackBId, LOCATOR_FAILING, createdAt = CREATED_AT + 5)

        val source = RoomMigrationAudioExportSource(database.migrationAudioExportDao())
        val beforeA = database.trackDao().mediaSourcesForTrack(trackAId)
        val beforeB = database.trackDao().mediaSourcesForTrack(trackBId)

        val candidates = source.candidates()
        assertEquals(
            listOf(TRACK_A_UUID, TRACK_A_UUID, TRACK_B_UUID, TRACK_B_UUID),
            candidates.map { it.trackExternalUuid },
        )
        assertEquals(
            listOf(LOCATOR_A, LOCATOR_A2, LOCATOR_MISSING, LOCATOR_FAILING),
            candidates.map { it.locator },
        )

        // AC1 — metadata only: a reader that fails on any call, no section rows,
        // and the database is byte-for-byte untouched.
        val metadataOnly = MigrationAudioPackager(source, ThrowingAudioReader)
        val metadataEstimate = metadataOnly.estimate(MigrationMediaPolicy.METADATA_ONLY)
        assertFalse(metadataEstimate.copiesAudio)
        assertEquals(4, metadataEstimate.candidateCount)
        assertEquals(0, metadataEstimate.fileCount)
        assertEquals(0L, metadataEstimate.totalBytes)
        val metadataCollection = metadataOnly.collect(MigrationMediaPolicy.METADATA_ONLY)
        assertEquals(emptyList<ExportedAudioFile>(), metadataCollection.entries)
        assertEquals(emptyList<IncludedAudio>(), metadataCollection.included)
        assertEquals(
            "[]",
            MigrationAudioExport.sectionsOf(metadataCollection.entries)
                .getValue(MigrationSections.AUDIO_FILES),
        )
        assertEquals(beforeA, database.trackDao().mediaSourcesForTrack(trackAId))
        assertEquals(beforeB, database.trackDao().mediaSourcesForTrack(trackBId))

        // AC2 — audio mode records source, relinking information and the file.
        val reader = FakeAudioReader(
            files = mutableMapOf(LOCATOR_A to FIRST_BYTES, LOCATOR_A2 to SECOND_BYTES),
            displayNames = mapOf(LOCATOR_A to "midnight.mp3", LOCATOR_A2 to "midnight-live.flac"),
            failing = setOf(LOCATOR_FAILING),
        )
        val packager = MigrationAudioPackager(source, reader)
        val collection = packager.collect(MigrationMediaPolicy.WITH_AUDIO)

        assertEquals(4, collection.entries.size)
        val included = collection.entries.filter { it.status == MigrationAudioExport.INCLUDED }
        assertEquals(
            listOf("audio/$TRACK_A_UUID.mp3", "audio/$TRACK_A_UUID-2.flac"),
            included.map { it.entryName },
        )
        included.forEach { entry ->
            assertEquals(TRACK_A_UUID, entry.trackUuid)
            assertEquals(MediaSourceKind.LOCAL_FILE.storageKey, entry.sourceKind)
            assertFalse(entry.sourceLocator.portable)
            assertTrue(entry.sourceLocator.relinkRequired)
            assertEquals(MigrationTrackExport.RELOCATE_NOTE, entry.sourceLocator.note)
            assertNull(entry.reason)
        }
        assertEquals(
            listOf(LOCATOR_A, LOCATOR_A2),
            included.map { it.sourceLocator.value },
        )
        assertEquals(FIRST_BYTES.size.toLong(), included.first().byteSize)
        assertEquals(SHA_FIRST, included.first().sha256)

        // AC4 — the two sources that cannot be packed are recorded, not dropped.
        val missing = collection.entries.single { it.sourceLocator.value == LOCATOR_MISSING }
        assertEquals(MigrationAudioExport.MISSING, missing.status)
        assertNull(missing.entryName)
        assertNull(missing.sha256)
        assertEquals(0L, missing.byteSize)
        assertTrue(missing.reason.orEmpty().isNotBlank())
        val uncopyable = collection.entries.single { it.sourceLocator.value == LOCATOR_FAILING }
        assertEquals(MigrationAudioExport.UNCOPYABLE, uncopyable.status)
        assertNull(uncopyable.entryName)
        assertNull(uncopyable.sha256)
        assertEquals(0L, uncopyable.byteSize)
        assertTrue(uncopyable.reason.orEmpty().isNotBlank())

        // The section round-trips through T16.1's Manifest with a count that
        // matches the array, so the package can be validated as a whole.
        val sections = MigrationAudioExport.sectionsOf(collection.entries)
        val decoded = MigrationAudioExport.decodeSection(sections)
        assertEquals(4, decoded.size)
        val summary = MigrationDataSummary.fromSections(sections)!!
        assertEquals(4, summary.audioFiles)
        val packageValue = MigrationPackage(
            manifest = MigrationManifest(
                exportedAt = EXPORTED_AT,
                appVersionName = "1.0",
                appVersionCode = 1L,
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary,
                mediaPolicy = MigrationMediaPolicy.WITH_AUDIO,
            ),
            sections = sections,
        )
        val text = when (val encoded = MigrationManifestCodec.encode(packageValue)) {
            is MigrationPackageEncode.Valid -> encoded.text
            is MigrationPackageEncode.Rejected -> throw AssertionError(encoded.reason)
        }
        val decodedPackage = when (val result = MigrationManifestCodec.decode(text)) {
            is MigrationPackageDecode.Valid -> result.migrationPackage
            is MigrationPackageDecode.Rejected -> throw AssertionError(result.reason)
        }
        assertTrue(
            MigrationChecksums.verify(
                decodedPackage.sections,
                decodedPackage.manifest.checksums,
            ).isEmpty(),
        )

        val copies = mutableMapOf<String, ByteArray>()
        packager.copyIncluded(
            collection = collection,
            sink = { entryName, bytes -> copies[entryName] = bytes },
        )
        val zipBytes = ByteArrayOutputStream().use { output ->
            MigrationPackageContainer.write(
                output = output,
                manifestText = text,
                audio = collection.included.map { it.entryName to copies.getValue(it.entryName) },
            )
            output.toByteArray()
        }
        // The manifest inside the archive is the same JSON text, unchanged.
        assertEquals(
            text,
            MigrationPackageContainer.readManifest(ByteArrayInputStream(zipBytes)),
        )
        assertEquals(
            listOf(
                MigrationPackageContainer.MANIFEST_ENTRY,
                "audio/$TRACK_A_UUID-2.flac",
                "audio/$TRACK_A_UUID.mp3",
            ),
            MigrationPackageContainer.listEntryNames(ByteArrayInputStream(zipBytes)),
        )
        assertArrayEquals(FIRST_BYTES, entryBytes(zipBytes, "audio/$TRACK_A_UUID.mp3"))
        assertArrayEquals(SECOND_BYTES, entryBytes(zipBytes, "audio/$TRACK_A_UUID-2.flac"))

        // AC3 — the estimate is visible and never opens a file.
        val openCallsBeforeEstimate = reader.openCalls
        val estimate = packager.estimate(MigrationMediaPolicy.WITH_AUDIO)
        assertTrue(estimate.copiesAudio)
        assertEquals(4, estimate.candidateCount)
        assertEquals(2, estimate.fileCount)
        assertEquals((FIRST_BYTES.size + SECOND_BYTES.size).toLong(), estimate.totalBytes)
        assertEquals(2, estimate.unknownSizeCount)
        assertTrue(estimate.describe(), estimate.describe().contains("37 B"))
        assertTrue(estimate.describe(), estimate.describe().contains("未获取到大小"))
        assertEquals("估算体积不得打开音频文件", openCallsBeforeEstimate, reader.openCalls)
        assertEquals(2, collection.estimate.fileCount)
        assertEquals(estimate.totalBytes, collection.estimate.totalBytes)

        // Determinism: the same database produces the same section bytes twice.
        assertEquals(
            MigrationAudioExport.encodeAudioFiles(collection.entries),
            MigrationAudioExport.encodeAudioFiles(
                packager.collect(MigrationMediaPolicy.WITH_AUDIO).entries,
            ),
        )

        // Exporting is read-only: every media row is exactly as it was.
        assertEquals(beforeA, database.trackDao().mediaSourcesForTrack(trackAId))
        assertEquals(beforeB, database.trackDao().mediaSourcesForTrack(trackBId))
    }

    /**
     * Two sources of one song with the same locator: the DAO's `createdAt, id`
     * tie-break decides, and the re-sort in the source must not shuffle equal
     * keys — otherwise the second source's `-2` entry could swap between runs.
     */
    @Test
    fun mediaSourcesOfOneSongKeepTheirInsertionOrderAndStayDeterministic() = runBlocking {
        val trackId = seedTrack(TRACK_A_UUID, "Midnight Static", CREATED_AT)
        seedSource(trackId, LOCATOR_A, createdAt = CREATED_AT + 10)
        seedSource(trackId, LOCATOR_A, createdAt = CREATED_AT + 30)
        seedSource(trackId, LOCATOR_A, createdAt = CREATED_AT + 20)

        val source = RoomMigrationAudioExportSource(database.migrationAudioExportDao())
        val candidates = source.candidates()

        assertEquals(3, candidates.size)
        assertTrue(candidates.all { it.locator == LOCATOR_A })
        assertEquals(candidates, source.candidates())

        val collection = MigrationAudioPackager(
            source = source,
            reader = FakeAudioReader(
                files = mutableMapOf(LOCATOR_A to FIRST_BYTES),
                displayNames = mapOf(LOCATOR_A to "midnight.mp3"),
            ),
        ).collect(MigrationMediaPolicy.WITH_AUDIO)

        assertEquals(
            listOf(
                "audio/$TRACK_A_UUID.mp3",
                "audio/$TRACK_A_UUID-2.mp3",
                "audio/$TRACK_A_UUID-3.mp3",
            ),
            collection.entries.map { it.entryName },
        )
    }

    private suspend fun seedTrack(externalUuid: String, title: String, createdAt: Long): Long =
        database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = externalUuid,
                title = title,
                artist = "The Static",
                durationMs = null,
                primaryLanguage = "en",
                sourceFingerprint = "fingerprint-$externalUuid",
                createdAt = createdAt,
            ),
        )

    private suspend fun seedSource(trackId: Long, locator: String, createdAt: Long) {
        database.trackDao().insertMediaSource(
            MediaSourceEntity(
                trackId = trackId,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = locator,
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "persisted",
                permissionDetail = null,
                createdAt = createdAt,
            ),
        )
    }

    private fun entryBytes(zipBytes: ByteArray, name: String): ByteArray =
        java.util.zip.ZipInputStream(ByteArrayInputStream(zipBytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == name) return zip.readBytes()
            }
            throw AssertionError("压缩包内缺少条目 $name")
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

    private class FakeAudioReader(
        private val files: MutableMap<String, ByteArray>,
        private val displayNames: Map<String, String> = emptyMap(),
        private val missing: Set<String> = emptySet(),
        private val failing: Set<String> = emptySet(),
    ) : MigrationAudioReader {
        var openCalls = 0
            private set

        override fun displayName(locator: String): String? = displayNames[locator]

        override fun byteSize(locator: String): Long? = when {
            locator in missing || locator in failing -> null
            else -> files[locator]?.size?.toLong()
        }

        override fun open(locator: String): InputStream? {
            openCalls++
            if (locator in failing) throw IOException("读取权限已失效")
            if (locator in missing) return null
            return files[locator]?.let { ByteArrayInputStream(it) }
        }
    }

    private companion object {
        const val TRACK_A_UUID = "11111111-1111-1111-1111-111111111111"
        const val TRACK_B_UUID = "22222222-2222-2222-2222-222222222222"
        const val LOCATOR_A = "content://media/external/audio/media/11"
        const val LOCATOR_A2 = "content://media/external/audio/media/12"
        const val LOCATOR_MISSING = "content://media/external/audio/media/21"
        const val LOCATOR_FAILING = "content://media/external/audio/media/22"
        const val CREATED_AT = 1_699_999_900_000L
        const val EXPORTED_AT = 1_700_000_200_000L

        val FIRST_BYTES: ByteArray = "first source audio".toByteArray(Charsets.UTF_8)
        val SECOND_BYTES: ByteArray = "second source audio".toByteArray(Charsets.UTF_8)
        val SHA_FIRST: String = sha256(FIRST_BYTES)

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
    }
}
