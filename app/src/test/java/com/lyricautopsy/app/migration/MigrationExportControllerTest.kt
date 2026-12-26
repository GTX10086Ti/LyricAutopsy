package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.MediaSourceKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

/**
 * T16.9 — the migration export service seam.
 *
 * The test drives the same public controller the UI drives, with in-memory
 * export sources and destinations. It states the four observable promises:
 * counts before any file is opened, cancellation during a long export,
 * cancellation leaving neither a half-written SAF document nor a temp file,
 * and a failed export that can be retried from the same preview.
 */
class MigrationExportControllerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `counts are previewed before any destination is opened`() = runBlocking {
        val handle = newHandle(audioCount = 3)
        handle.controller.prepare(MigrationMediaPolicy.WITH_AUDIO)
        awaitPhase(handle.controller, MigrationExportPhase.READY)

        val state = handle.controller.state.value
        val preview = state.preview ?: throw AssertionError("no preview: $state")
        assertEquals(1, preview.summary.tracks)
        assertEquals(1, preview.summary.lexemes)
        assertEquals(1, preview.summary.reviewEvents)
        assertEquals(3, preview.summary.audioFiles)
        assertTrue(preview.countsLabel().contains("歌曲 1"))
        assertTrue(preview.countsLabel().contains("词条 1"))
        assertTrue(preview.countsLabel().contains("复习事件 1"))
        assertTrue(preview.countsLabel().contains("音频 3"))
        assertTrue(preview.estimate().contains("3 个文件"))
        assertEquals(0, handle.destination.openCount)
        assertTempEmpty(handle)
    }

    @Test
    fun `include dictionaries choice is previewed and written into v3 settings`() = runBlocking {
        val handle = newHandle(audioCount = 0)
        val omittedDestination = MemoryDestination()

        handle.controller.prepare(MigrationMediaPolicy.METADATA_ONLY, includeDictionaries = false)
        awaitPhase(handle.controller, MigrationExportPhase.READY)
        val omittedPreview = handle.controller.state.value.preview
            ?: throw AssertionError("no preview")
        assertEquals(false, omittedPreview.includeDictionaries)
        assertEquals(2, omittedPreview.summary.vocabularySettings)
        assertEquals(0, omittedPreview.summary.vocabularyEntries)
        assertEquals(0, omittedDestination.openCount)

        handle.controller.start(MigrationMediaPolicy.METADATA_ONLY, omittedDestination, false)
        awaitPhase(handle.controller, MigrationExportPhase.SUCCEEDED)
        val omittedVerified = MigrationPackageVerifier.verify {
            ByteArrayInputStream(omittedDestination.bytes())
        } as? MigrationPackageVerification.Verified
            ?: throw AssertionError("omitted-dictionary package did not verify")
        val omittedSettings = MigrationVocabularyExport.decodeSettings(
            omittedVerified.packageValue.sections.getValue(MigrationSections.VOCABULARY_SETTINGS),
        )
        assertTrue(omittedSettings.all { !it.dictionaryIncluded })
        assertEquals(
            "[]",
            omittedVerified.packageValue.sections.getValue(MigrationSections.VOCABULARY_ENTRIES),
        )

        val includedDestination = MemoryDestination()
        handle.controller.prepare(MigrationMediaPolicy.METADATA_ONLY, includeDictionaries = true)
        awaitPhase(handle.controller, MigrationExportPhase.READY)
        assertEquals(true, handle.controller.state.value.preview?.includeDictionaries)
        handle.controller.start(MigrationMediaPolicy.METADATA_ONLY, includedDestination)
        awaitPhase(handle.controller, MigrationExportPhase.SUCCEEDED)
        val includedVerified = MigrationPackageVerifier.verify {
            ByteArrayInputStream(includedDestination.bytes())
        } as? MigrationPackageVerification.Verified
            ?: throw AssertionError("included-dictionary package did not verify")
        val includedSettings = MigrationVocabularyExport.decodeSettings(
            includedVerified.packageValue.sections.getValue(MigrationSections.VOCABULARY_SETTINGS),
        )
        assertTrue(includedSettings.all { it.dictionaryIncluded })
    }

    @Test
    fun `a long export can be cancelled before the destination is opened`() = runBlocking {
        lateinit var controller: MigrationExportController
        val reader = FakeAudioReader(audioFiles(count = 8)) { locator ->
            // Cancel in the middle of hashing, i.e. after several files have
            // already been read but long before the SAF destination is touched.
            if (locator == locatorAt(2)) controller.cancel()
        }
        val handle = newHandle(audioCount = 8, reader = reader)
        controller = handle.controller

        controller.prepare(MigrationMediaPolicy.WITH_AUDIO)
        awaitPhase(controller, MigrationExportPhase.CANCELLED)

        assertTrue("cancellation must be explicit", handle.controller.state.value.failure == null)
        assertTrue(handle.reader.opens < 8)
        assertEquals(0, handle.destination.openCount)
        assertTempEmpty(handle)
    }

    @Test
    fun `cancelling while publishing deletes the partial document and temp file`() = runBlocking {
        lateinit var controller: MigrationExportController
        val handle = newHandle(audioCount = 0)
        controller = handle.controller
        val destination = MemoryDestination(onWrite = { controller.cancel() })

        controller.prepare(MigrationMediaPolicy.METADATA_ONLY)
        awaitPhase(controller, MigrationExportPhase.READY)
        controller.start(MigrationMediaPolicy.METADATA_ONLY, destination)
        awaitPhase(controller, MigrationExportPhase.CANCELLED)

        assertEquals(1, destination.deleteCount)
        assertEquals(0, destination.bytes().size)
        assertNull(controller.state.value.failure)
        assertTempEmpty(handle)
    }

    @Test
    fun `a failed export keeps the preview and can be retried`() = runBlocking {
        val handle = newHandle(audioCount = 0)
        val destination = MemoryDestination(failuresBeforeSuccess = 1)
        val controller = handle.controller

        controller.prepare(MigrationMediaPolicy.METADATA_ONLY)
        awaitPhase(controller, MigrationExportPhase.READY)
        controller.start(MigrationMediaPolicy.METADATA_ONLY, destination)
        awaitPhase(controller, MigrationExportPhase.FAILED)
        assertTrue(controller.state.value.failure!!.contains("模拟写入失败"))
        assertTrue(controller.state.value.canRetry)
        assertNotNull(controller.state.value.preview)
        assertTempEmpty(handle)

        controller.retry()
        awaitPhase(controller, MigrationExportPhase.SUCCEEDED)

        assertEquals(2, destination.openCount)
        assertNotNull(controller.state.value.preview)
        val verification = MigrationPackageVerifier.verify { ByteArrayInputStream(destination.bytes()) }
        assertTrue(
            "published package must verify: $verification",
            verification is MigrationPackageVerification.Verified,
        )
        assertTempEmpty(handle)
    }

    private suspend fun awaitPhase(
        controller: MigrationExportController,
        phase: MigrationExportPhase,
    ) = withTimeout(5_000) {
        while (controller.state.value.phase != phase) {
            delay(5)
        }
    }

    private fun assertTempEmpty(handle: Handle) {
        assertEquals("临时目录不得残留半成品：${handle.tempDir.listFiles()?.toList()}", 0, handle.tempDir.listFiles()?.size ?: 0)
    }

    private fun newHandle(
        audioCount: Int = 0,
        reader: FakeAudioReader? = null,
    ): Handle {
        val actualReader = reader ?: FakeAudioReader(audioFiles(audioCount))
        val tempDir = temporaryFolder.newFolder("export-${System.nanoTime()}")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val packager = MigrationAudioPackager(
            source = FakeAudioSource(audioCount),
            reader = actualReader,
        )
        val assembler = MigrationPackageAssembler(
            tracks = FakeTrackSource(),
            lexemes = FakeLexemeSource(),
            userContent = FakeUserContentSource(),
            review = FakeReviewSource(),
            grammar = FakeGrammarSource(),
            audio = packager,
            appIdentity = MigrationAppIdentity("9.9.9-test", 909L),
            now = { 1_700_000_900_000L },
        )
        return Handle(
            controller = MigrationExportController(assembler, packager, tempDir, scope),
            destination = MemoryDestination(),
            tempDir = tempDir,
            reader = actualReader,
        )
    }

    private data class Handle(
        val controller: MigrationExportController,
        val destination: MemoryDestination,
        val tempDir: java.io.File,
        val reader: FakeAudioReader,
    )

    private class FakeTrackSource : MigrationTrackExportSource {
        override suspend fun snapshot(): MigrationTrackExportSnapshot = MigrationTrackExportSnapshot(
            tracks = listOf(
                ExportedTrack(
                    externalUuid = "track-uuid",
                    title = "Midnight Static",
                    artist = "Test Artist",
                    durationMs = 120_000L,
                    primaryLanguage = "en",
                    isMixedLanguage = false,
                    sourceFingerprint = "fingerprint-1",
                    createdAt = 1_700_000_000_000L,
                    mediaSources = emptyList(),
                ),
            ),
            lyricLines = listOf(
                ExportedLyricLine(
                    trackUuid = "track-uuid",
                    lineKey = "en|Every memory seems to linger|1",
                    language = "en",
                    lineOrder = 1,
                    rawText = "[00:01.00]Every memory seems to linger",
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    normalizedText = "Every memory seems to linger",
                    startTimeMs = 1_000L,
                    endTimeMs = 4_000L,
                    timingSource = "DERIVED",
                    validityState = "VALID",
                    inlineTimingMs = null,
                ),
            ),
            lyricVersions = listOf(
                ExportedLyricVersion(
                    trackUuid = "track-uuid",
                    versionUuid = "track-uuid",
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
    }

    private class FakeLexemeSource : MigrationLexemeExportSource {
        override suspend fun snapshot(): MigrationLexemeExportSnapshot = MigrationLexemeExportSnapshot(
            lexemes = listOf(
                ExportedLexeme(
                    externalUuid = LEXEME_UUID,
                    language = "en",
                    normalizedForm = "linger",
                    displayForm = "linger",
                    partOfSpeech = "verb",
                    ipa = null,
                    reading = null,
                    baseMeaning = "停留",
                    meaningSource = "DICTIONARY",
                    createdAt = 1_700_000_000_000L,
                ),
            ),
            occurrences = emptyList(),
            languagePacks = emptyList(),
        )
    }

    private class FakeUserContentSource : MigrationUserContentExportSource {
        override suspend fun snapshot(): MigrationUserContentExportSnapshot =
            MigrationUserContentExportSnapshot(emptyList())
    }

    private class FakeReviewSource : MigrationReviewExportSource {
        override suspend fun snapshot(): MigrationReviewExportSnapshot = MigrationReviewExportSnapshot(
            states = listOf(
                ExportedReviewState(
                    lexemeUuid = LEXEME_UUID,
                    lastRating = "KNOW",
                    lastReviewedAt = 1_700_000_100_000L,
                    dueAt = 1_700_086_400_000L,
                    reviewCount = 1,
                    updatedAt = 1_700_000_100_000L,
                ),
            ),
            events = listOf(
                ExportedReviewEvent(
                    lexemeUuid = LEXEME_UUID,
                    externalUuid = "event-uuid",
                    initialRating = "FUZZY",
                    finalRating = "KNOW",
                    wasRerated = true,
                    detailOpened = true,
                    occurredAt = 1_700_000_100_000L,
                    responseTimeMs = 1_200L,
                    schedulerVersion = "v1",
                ),
            ),
        )
    }

    private class FakeGrammarSource : MigrationGrammarExportSource {
        override suspend fun snapshot(): MigrationGrammarExportSnapshot =
            MigrationGrammarExportSnapshot(emptyList())
    }

    private class FakeAudioSource(
        private val count: Int,
    ) : MigrationAudioExportSource {
        override suspend fun candidates(): List<ExportedAudioCandidate> =
            (0 until count).map { index ->
                ExportedAudioCandidate(
                    trackExternalUuid = "track-uuid",
                    sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                    locator = MigrationExportControllerTest.locatorAt(index),
                    healthState = "HEALTHY",
                    permissionState = "persisted",
                )
            }
    }

    private class FakeAudioReader(
        private val files: Map<String, ByteArray>,
        private val onOpen: (String) -> Unit = {},
    ) : MigrationAudioReader {
        var opens: Int = 0
            private set

        override fun displayName(locator: String): String? = "song.mp3"

        override fun byteSize(locator: String): Long? = files[locator]?.size?.toLong()

        override fun open(locator: String): InputStream? {
            opens++
            onOpen(locator)
            return files[locator]?.let { ByteArrayInputStream(it) }
        }
    }

    private class MemoryDestination(
        private val failuresBeforeSuccess: Int = 0,
        private val onWrite: () -> Unit = {},
    ) : MigrationExportDestination {
        var openCount: Int = 0
            private set
        var deleteCount: Int = 0
            private set
        private val output = ByteArrayOutputStream()

        override fun openOutput(): OutputStream {
            openCount++
            if (openCount <= failuresBeforeSuccess) {
                throw IOException("模拟写入失败")
            }
            return object : FilterOutputStream(output) {
                override fun write(byte: Int) {
                    onWrite()
                    super.write(byte)
                }

                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    onWrite()
                    super.write(bytes, offset, length)
                }
            }
        }

        override fun delete() {
            deleteCount++
            output.reset()
        }

        fun bytes(): ByteArray = output.toByteArray()
    }

    private companion object {
        const val LEXEME_UUID = "lexeme-stable-uuid"

        fun audioFiles(count: Int): Map<String, ByteArray> =
            (0 until count).associate { locatorAt(it) to "audio-$it".toByteArray(Charsets.UTF_8) }

        fun locatorAt(index: Int): String =
            String.format(Locale.US, "content://media/external/audio/media/%d", index + 1)
    }
}
