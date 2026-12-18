package com.lyricautopsy.app.library

import android.content.Context
import android.os.Environment
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.audioimport.AndroidAudioImportEnvironment
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioImportDraftFactory
import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.audioimport.UriGrantSnapshot
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackPersistOutcome
import com.lyricautopsy.app.lyricimport.LrcParseResult
import com.lyricautopsy.app.lyricimport.ParsedLyricLine
import com.lyricautopsy.app.trackbundle.AudioMetadata
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackBundleFingerprint
import com.lyricautopsy.app.trackbundle.TrackLyrics
import com.lyricautopsy.app.trackbundle.TrackMediaLocator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.PI
import kotlin.math.sin

/**
 * Ticket 24 · S1.03–04, S5.01–03, S6.02–04 · Stories 9–11, 48, 51–52 · Database §§2, 5–6.
 *
 * Device evidence against a file-backed Room v14 database with real file IO:
 * persisted access, readable then expired temporary access, a revoked grant,
 * app-private restores (including legacy lowercase persisted), guarded refresh
 * and no import copy.
 */
@RunWith(AndroidJUnit4::class)
class Ticket24MediaAccessDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var databaseName: String
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var environment: DeviceEnvironment
    private val createdFiles = mutableListOf<File>()

    @Before
    fun setUp() {
        databaseName = "ticket24-${UUID.randomUUID()}.db"
        database = openDatabase()
        environment = DeviceEnvironment(context)
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
        context.deleteDatabase(databaseName)
        createdFiles.forEach { runCatching { it.delete() } }
    }

    private fun openDatabase(): LyricAutopsyDatabase =
        Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, databaseName)
            .allowMainThreadQueries()
            .build()

    private fun reopen(): LyricAutopsyDatabase {
        database.close()
        database = openDatabase()
        return database
    }

    private fun repository(): TrackImportRepositoryImpl =
        TrackImportRepositoryImpl(dataSource = database.trackDao(), audioImportEnvironment = environment)

    @Test
    fun persistedAccessSurvivesReopenThenRevokedGrantMarksItStaleWithReason() = runBlocking {
        val sourceFile = sourceWavFile("persisted")
        val sourceUri = "file://${sourceFile.absolutePath}"
        val draft = AudioImportDraft(
            uriString = sourceUri,
            fileName = sourceFile.name,
            permissionState = AudioUriPermissionState.Persisted,
            durationMs = 500L,
        )
        environment.grantPersisted(sourceUri)
        val saved = repository().persist(
            bundleFor(sourceUri, draft.fileName, AudioUriPermissionState.Persisted),
        ) as TrackImportResult.Saved
        val trackUuid = saved.externalUuid

        // Reopen the file-backed database: the persisted grant still verifies.
        reopen()
        val reopened = repository().refreshMediaHealth(saved.trackId)
        assertEquals(MediaHealthState.HEALTHY, reopened?.healthState)
        assertEquals("PERSISTED", database.trackDao().mediaSourcesForTrack(saved.trackId).single().permissionState)

        // Revoke the grant: the next real probe becomes stale with a reason.
        environment.revokePersisted(sourceUri)
        val stale = repository().refreshMediaHealth(saved.trackId)
        assertEquals(MediaHealthState.STALE_PERMISSION, stale?.healthState)
        assertTrue(stale?.detail.orEmpty().contains("重新关联音频"))
        val stored = database.trackDao().mediaSourcesForTrack(saved.trackId).single()
        assertEquals(MediaHealthState.STALE_PERMISSION.storageKey, stored.healthState)
        assertEquals(trackUuid, database.trackDao().findByExternalUuid(trackUuid)?.externalUuid)
        // Library projection exposes the same state for the shared decision.
        val row = database.trackDao().observeLibrary().first().single { it.trackId == saved.trackId }
        assertEquals(MediaHealthState.STALE_PERMISSION.storageKey, row.mediaHealthState)
        assertEquals("PERSISTED", row.mediaPermissionState)
    }

    @Test
    fun guardedRefreshDiscardsALateProbeAfterANewerBindingInRoom() = runBlocking {
        val sourceFile = sourceWavFile("late-probe")
        val oldUri = "file://${sourceFile.absolutePath}"
        val newerUri = "content://provider/audio/newer-binding"
        environment.grantPersisted(oldUri)
        val saved = repository().persist(
            bundleFor(oldUri, sourceFile.name, AudioUriPermissionState.Persisted),
        ) as TrackImportResult.Saved
        val original = database.trackDao().mediaSourcesForTrack(saved.trackId).single()

        environment.onGrantCheck = {
            // A newer relink commits while the old access probe is in flight.
            database.openHelper.writableDatabase.execSQL(
                "UPDATE media_sources SET locator = ?, recordingRevision = ?, " +
                    "healthState = ?, permissionDetail = NULL WHERE id = ?",
                arrayOf(
                    newerUri,
                    original.recordingRevision + 1,
                    MediaHealthState.HEALTHY.storageKey,
                    original.mediaSourceId,
                ),
            )
            environment.revokePersisted(oldUri)
        }
        val result = repository().refreshMediaHealth(saved.trackId)

        assertNull(result)
        val current = database.trackDao().mediaSourcesForTrack(saved.trackId).single()
        assertEquals(newerUri, current.locator)
        assertEquals(original.recordingRevision + 1, current.recordingRevision)
        assertEquals(MediaHealthState.HEALTHY.storageKey, current.healthState)
        assertEquals(null, current.permissionDetail)
    }

    @Test
    fun readableTemporaryAccessIsAcceptedThenExpiresAndLeavesNoImportCopy() = runBlocking {
        val sourceBytes = wavBytes()
        val sourceFile = sourceWavFile("temporary", sourceBytes)
        val sourceUri = "file://${sourceFile.absolutePath}"
        val beforeAppStorage = snapshotAppStorage()
        val factory = AudioImportDraftFactory(environment)
        environment.failPersist = true

        // Failed persist attempt: the readable stream is accepted as temporary.
        val draft = factory.createDraft(
            uriString = sourceUri,
            grant = UriGrantSnapshot(hasReadPermission = true, canPersistReadPermission = true),
        )
        assertEquals(AudioUriPermissionState.NotPersistable, draft.permissionState)
        assertTrue(draft.canProceedToLyrics)

        val saved = repository().persist(
            bundleFor(sourceUri, draft.fileName, AudioUriPermissionState.NotPersistable),
        ) as TrackImportResult.Saved
        val readable = repository().refreshMediaHealth(saved.trackId)
        assertEquals(MediaHealthState.NOT_PERSISTABLE, readable?.healthState)
        val readableSource = database.trackDao().mediaSourcesForTrack(saved.trackId).single()
        assertTrue(readableSource.toMediaHealthDecision().isTemporary)
        assertEquals("仅临时可读，失效后可重新关联", readableSource.toMediaHealthDecision().warning)

        // The temporary grant expires: the file is no longer readable.
        val expiredFile = File(sourceFile.parentFile, sourceFile.name + ".expired")
        assertTrue(sourceFile.renameTo(expiredFile))
        val expired = repository().refreshMediaHealth(saved.trackId)
        assertEquals(MediaHealthState.STALE_PERMISSION, expired?.healthState)
        assertTrue(expired?.detail.orEmpty().contains("重新关联音频"))
        assertEquals(
            MediaHealthState.STALE_PERMISSION.storageKey,
            database.trackDao().mediaSourcesForTrack(saved.trackId).single().healthState,
        )
        assertTrue(expiredFile.renameTo(sourceFile))

        // Relinking accepts readable temporary audio, keeps Song identity and
        // bumps the recording revision.
        val trackBefore = database.trackDao().findByExternalUuid(saved.externalUuid)!!
        val relinked = repository().relinkMedia(
            saved.trackId,
            AudioImportDraft(sourceUri, draft.fileName, AudioUriPermissionState.NotPersistable),
        )
        assertTrue(relinked is TrackRelinkResult.Success)
        val afterRelink = database.trackDao().mediaSourcesForTrack(saved.trackId).single()
        assertEquals("NOT_PERSISTABLE", afterRelink.permissionState)
        assertEquals(MediaHealthState.NOT_PERSISTABLE.storageKey, afterRelink.healthState)
        assertEquals(1, afterRelink.recordingRevision)
        assertEquals(trackBefore.sourceFingerprint, database.trackDao().findByExternalUuid(saved.externalUuid)?.sourceFingerprint)
        assertEquals(1, database.trackDao().observeLibrary().first().count { it.trackId == saved.trackId })

        // The source file is untouched and app storage has no import copy.
        assertTrue(sourceFile.exists())
        assertTrue(sourceBytes.contentEquals(sourceFile.readBytes()))
        val newFiles = snapshotAppStorage() - beforeAppStorage
        val sourceDigest = sha256(sourceBytes)
        assertTrue(
            "app storage must not contain an import copy: $newFiles",
            newFiles.none { file ->
                file.name.contains(sourceFile.nameWithoutExtension) ||
                    runCatching { sha256(file.readBytes()) == sourceDigest }.getOrDefault(false)
            },
        )
    }

    @Test
    fun verifiedAppPrivateRestoresNeedOwnershipAndAccessWithoutADocumentGrant() = runBlocking {
        val privateDir = File(context.filesDir, "migration-import-audio").apply { mkdirs() }
        val restored = File(privateDir, "restored-${UUID.randomUUID()}.wav").apply {
            writeBytes(wavBytes())
        }
        createdFiles += restored
        val locator = "file://${restored.absolutePath}"
        val dao = database.trackDao()
        val saved = dao.persistIfAbsent(
            track = TrackEntity(
                externalUuid = UUID.randomUUID().toString(),
                title = "Restored",
                artist = null,
                durationMs = 500L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "restored-source-fingerprint",
                createdAt = 1L,
            ),
            mediaSource = MediaSourceEntity(
                trackId = 0L,
                sourceKind = "LOCAL_FILE",
                locator = locator,
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = APP_PRIVATE_PERMISSION,
                permissionDetail = null,
                createdAt = 1L,
            ),
        ) as TrackPersistOutcome.Saved

        val verified = repository().refreshMediaHealth(saved.trackId)
        assertEquals(MediaHealthState.HEALTHY, verified?.healthState)
        assertEquals(0, environment.grantChecks)

        // Legacy lowercase persisted record with an app-private locator.
        val legacySource = dao.mediaSourcesForTrack(saved.trackId).single()
        dao.updateMediaSource(legacySource.copy(permissionState = "persisted"))
        environment.resetGrantChecks()
        val legacyVerified = repository().refreshMediaHealth(saved.trackId)
        assertEquals(MediaHealthState.HEALTHY, legacyVerified?.healthState)
        assertEquals(0, environment.grantChecks)

        // Missing restored bytes become stale and offer relinking.
        assertTrue(restored.delete())
        val missing = repository().refreshMediaHealth(saved.trackId)
        assertEquals(MediaHealthState.STALE_PERMISSION, missing?.healthState)
        assertTrue(missing?.detail.orEmpty().contains("重新关联音频"))
    }

    private fun sourceWavFile(
        label: String,
        bytes: ByteArray = wavBytes(),
    ): File {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC), "ticket24")
            .apply { mkdirs() }
        val file = File(dir, "ticket24-$label-${UUID.randomUUID()}.wav")
        file.writeBytes(bytes)
        createdFiles += file
        return file
    }

    private fun snapshotAppStorage(): Set<File> {
        fun walk(root: File?): List<File> =
            if (root == null || !root.exists()) emptyList()
            else root.walkTopDown().filter { it.isFile }.toList()
        return (walk(context.filesDir) + walk(context.cacheDir)).toSet()
    }

    private fun bundleFor(
        uriString: String,
        fileName: String,
        permissionState: AudioUriPermissionState,
    ): TrackBundle {
        val lines = listOf("[00:01.00]Hello world", "[00:02.00]Second line")
        val parse = LrcParseResult(
            lines = lines.mapIndexed { index, raw ->
                ParsedLyricLine(
                    startTimeMs = 1_000L + index * 1_000L,
                    text = raw.substringAfter(']'),
                    rawLine = raw,
                    lineNumber = index + 1,
                )
            },
        )
        return TrackBundle(
            draftId = "ticket24-${UUID.randomUUID()}",
            metadata = AudioMetadata("Ticket 24 Song", "Test Artist", 500L),
            mediaLocator = TrackMediaLocator(uriString = uriString, permissionState = permissionState),
            lyrics = TrackLyrics(fileName = "ticket24.lrc", parseResult = parse, rawLines = lines),
            sourceFingerprint = TrackBundleFingerprint.calculate(uriString, lines),
        )
    }

    private class DeviceEnvironment(private val context: Context) : AudioImportEnvironment {
        private val real = AndroidAudioImportEnvironment(context)
        private val granted = mutableSetOf<String>()
        var failPersist = false
        var grantChecks = 0
            private set
        var onGrantCheck: ((String) -> Unit)? = null

        fun resetGrantChecks() {
            grantChecks = 0
        }

        fun grantPersisted(uriString: String) {
            granted += uriString
        }

        fun revokePersisted(uriString: String) {
            granted.remove(uriString)
        }

        override fun resolveDisplayName(uriString: String): String = real.resolveDisplayName(uriString)
        override fun resolveMimeType(uriString: String): String? = real.resolveMimeType(uriString)
        override fun resolveDurationMs(uriString: String): Long? = real.resolveDurationMs(uriString)
        override fun canRead(uriString: String): Boolean = real.canRead(uriString)
        override fun containsAudioTrack(uriString: String): Boolean = real.containsAudioTrack(uriString)
        override fun isAppPrivateFile(uriString: String): Boolean = real.isAppPrivateFile(uriString)

        override fun persistReadPermission(uriString: String) {
            if (failPersist) throw SecurityException("provider does not persist this grant")
            granted += uriString
        }

        override fun hasPersistedReadPermission(uriString: String): Boolean {
            grantChecks += 1
            onGrantCheck?.invoke(uriString)
            return uriString in granted
        }
    }

    private companion object {
        fun wavBytes(durationMs: Int = 400, sampleRate: Int = 8_000): ByteArray {
            val samples = sampleRate * durationMs / 1_000
            val dataSize = samples * 2
            val out = ByteArrayOutputStream()
            fun le16(value: Int) {
                out.write(value and 0xFF)
                out.write((value ushr 8) and 0xFF)
            }
            fun le32(value: Int) {
                out.write(value and 0xFF)
                out.write((value ushr 8) and 0xFF)
                out.write((value ushr 16) and 0xFF)
                out.write((value ushr 24) and 0xFF)
            }
            out.write("RIFF".toByteArray())
            le32(36 + dataSize)
            out.write("WAVE".toByteArray())
            out.write("fmt ".toByteArray())
            le32(16)
            le16(1)
            le16(1)
            le32(sampleRate)
            le32(sampleRate * 2)
            le16(2)
            le16(16)
            out.write("data".toByteArray())
            le32(dataSize)
            for (i in 0 until samples) {
                val sample = (sin(2.0 * PI * 440.0 * i / sampleRate) * 8_000).toInt()
                le16(sample and 0xFFFF)
            }
            return out.toByteArray()
        }

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
