package com.lyricautopsy.app.migration

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.library.LineKey
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.InputStream

/**
 * T16.8 end-to-end against real Room: the production assembler reads all six
 * export seams, records the installed app's version and produces a document the
 * verifier accepts in full.
 *
 * The audio reader throws on every call because this export is metadata-only;
 * that is the strongest proof the assembly never opens a file it does not need.
 */
@RunWith(AndroidJUnit4::class)
class MigrationPackageAssemblyDeviceTest {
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
    fun assembledPackageCarriesEverySectionAndTheInstalledAppVersion() = runBlocking {
        val trackId = seedTrack()
        seedMediaSource(trackId)
        seedLyricLine(trackId)

        val assembler = MigrationPackageAssembler(
            tracks = RoomMigrationTrackExportSource(database.migrationTrackExportDao()),
            lexemes = RoomMigrationLexemeExportSource(database.migrationLexemeExportDao()),
            userContent = RoomMigrationUserContentExportSource(
                database.migrationUserContentExportDao(),
            ),
            review = RoomMigrationReviewExportSource(database.migrationReviewExportDao()),
            grammar = RoomMigrationGrammarExportSource(database.migrationGrammarExportDao()),
            audio = MigrationAudioPackager(
                source = RoomMigrationAudioExportSource(database.migrationAudioExportDao()),
                reader = ThrowingAudioReader,
            ),
            appIdentity = MigrationExportModule.provideMigrationAppIdentity(),
            now = { EXPORTED_AT },
        )

        val result = assembler.assemble(MigrationMediaPolicy.METADATA_ONLY)
        val assembly = (result as? MigrationPackageAssemblyResult.Ready
            ?: throw AssertionError("expected Ready, got $result")).assembly
        val manifest = assembly.packageValue.manifest

        assertEquals(MigrationSections.ALL, assembly.packageValue.sections.keys.toList())
        assertEquals(1, manifest.dataSummary.tracks)
        assertEquals(1, manifest.dataSummary.lyricLines)
        assertEquals(0, manifest.dataSummary.audioFiles)
        assertEquals("[]", assembly.packageValue.sections.getValue(MigrationSections.AUDIO_FILES))
        assertEquals(EXPORTED_AT, manifest.exportedAt)
        assertEquals(MigrationMediaPolicy.METADATA_ONLY, manifest.mediaPolicy)

        // AC3: the recorded version is the installed build's, not a test constant.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        @Suppress("DEPRECATION")
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        assertEquals(packageInfo.versionName, manifest.appVersionName)
        @Suppress("DEPRECATION")
        val installedCode = packageInfo.versionCode.toLong()
        assertEquals(installedCode, manifest.appVersionCode)

        // AC1/AC2: the verifier re-hashes every section and reports the version.
        val verification = MigrationPackageVerifier.verify(assembly.packageText)
        val verified = verification as? MigrationPackageVerification.Verified
            ?: throw AssertionError("expected Verified, got $verification")
        assertEquals(MigrationSections.ALL, verified.sections.map { it.name })
        assertEquals(MIGRATION_PACKAGE_SCHEMA_VERSION, verified.packageValue.manifest.schemaVersion)
        assertTrue(verified.audioEntries.isEmpty())
    }

    private suspend fun seedTrack(): Long = database.trackDao().insertTrack(
        TrackEntity(
            externalUuid = TRACK_UUID,
            title = "Song A",
            artist = "Artist A",
            durationMs = 210_000L,
            primaryLanguage = "en",
            isMixedLanguage = false,
            sourceFingerprint = "fingerprint-a",
            createdAt = 1_700_000_000_000L,
        ),
    )

    private suspend fun seedMediaSource(trackId: Long) {
        database.trackDao().insertMediaSource(
            MediaSourceEntity(
                trackId = trackId,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = MEDIA_URI,
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "persisted",
                permissionDetail = null,
                createdAt = 1_700_000_001_000L,
            ),
        )
    }

    private suspend fun seedLyricLine(trackId: Long) {
        database.trackDao().insertLyricLines(
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 1,
                    rawStartTimeMs = 12_000L,
                    rawEndTimeMs = 15_000L,
                    rawLineNumber = 1,
                    rawText = "[00:12.00]raw line",
                    startTimeMs = 12_500L,
                    endTimeMs = 16_000L,
                    timingSource = LyricTimingSource.RAW.storageKey,
                    normalizedText = "raw line",
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = LineKey.of("en", "raw line", 1),
                ),
            ),
        )
    }

    private object ThrowingAudioReader : MigrationAudioReader {
        override fun displayName(locator: String): String? =
            throw AssertionError("仅元数据导出不得询问音频文件名")

        override fun byteSize(locator: String): Long? =
            throw AssertionError("仅元数据导出不得读取音频大小")

        override fun open(locator: String): InputStream =
            throw AssertionError("仅元数据导出不得打开音频文件")
    }

    private companion object {
        const val TRACK_UUID = "track-stable-uuid"
        const val MEDIA_URI = "content://media/external/audio/media/1"
        const val EXPORTED_AT = 1_700_000_900_000L
    }
}
