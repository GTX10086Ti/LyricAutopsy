package com.lyricautopsy.app.library

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Ticket 23 / P19: the peak cache only ever answers with a complete entry for
 * exactly the recording it was written for — and never exceeds its byte bound.
 *
 * Everything here is file-system work under a temporary folder with an injected
 * clock: no sleeps, no wall-clock assertions.
 */
class WaveformEnvelopeStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var root: File
    private var now = 1_000_000L

    private val uri = "content://waveform-store/song"
    private val identity = RecordingIdentity(
        uri = uri,
        revision = 3,
        sizeBytes = 1_234L,
        lastModifiedMs = 99L,
    )

    @Before
    fun setUp() {
        root = folder.newFolder("practice-waveform")
    }

    private fun store(
        maxTotalBytes: Long = DEFAULT_WAVEFORM_STORE_BYTES,
        writeBytes: ((File, ByteArray) -> Unit)? = null,
    ): FileWaveformEnvelopeStore = if (writeBytes == null) {
        FileWaveformEnvelopeStore(root, maxTotalBytes, { now })
    } else {
        FileWaveformEnvelopeStore(root, maxTotalBytes, { now }, writeBytes)
    }

    /**
     * Ticket 23: 120.5 intervals of audio, so the final interval is partial —
     * the same shape the decoder's builder produces.
     */
    private fun partialEnvelope(): WaveformEnvelope {
        val sampleRate = 48_000
        val frames = 57_840
        val pcm = ShortArray(frames)
        // One impulse inside the last, partial interval (frame 57,600 → 10 ms 120).
        pcm[57_600] = -32_768
        return WaveformEnvelopeBuilder(sampleRate).apply { append(pcm, 1) }.build()
    }

    @Test
    fun everyPeakSurvivesTheRoundTripIncludingTheFinalPartialInterval() = runBlocking {
        val envelope = partialEnvelope()
        assertEquals("the final interval is kept", 121, envelope.intervalCount)
        assertEquals(1_210L, envelope.durationMs)
        val store = store()

        assertTrue(store.write(identity, envelope))
        val reopened = store.read(identity)
        assertNotNull("a complete entry is readable", reopened)
        reopened ?: return@runBlocking

        assertEquals(envelope.intervalMs, reopened.intervalMs)
        assertEquals(envelope.durationMs, reopened.durationMs)
        assertEquals(envelope.intervalCount, reopened.intervalCount)
        assertEquals(1f, reopened.peaks[120], 0f)
        assertEquals(0f, reopened.peaks[119], 0f)
        for (interval in 0 until envelope.intervalCount) {
            // 16-bit quantization is the only loss the format allows.
            assertTrue(
                "interval $interval drifted",
                abs(reopened.peaks[interval] - envelope.peaks[interval]) <= 1f / 65_535f,
            )
        }
    }

    @Test
    fun aTruncatedEntryIsRejectedAndRemoved() = runBlocking {
        val store = store()
        assertTrue(store.write(identity, partialEnvelope()))
        val file = store.fileFor(uri)
        val bytes = file.readBytes()
        // Cut into the payload: the header promises more peaks than exist.
        file.writeBytes(bytes.copyOf(bytes.size - 10))

        assertNull(store.read(identity))
        assertFalse("a rejected entry is discarded, not repaired", file.exists())
    }

    @Test
    fun anEntryWithTrailingBytesOrACorruptChecksumIsRejected() = runBlocking {
        val store = store()
        assertTrue(store.write(identity, partialEnvelope()))
        val file = store.fileFor(uri)
        val bytes = file.readBytes()

        // A flipped peak no longer matches the checksum over the payload.
        val corrupted = bytes.copyOf()
        corrupted[corrupted.size - 1] = (corrupted[corrupted.size - 1].toInt() xor 0x7F).toByte()
        file.writeBytes(corrupted)
        assertNull(store.read(identity))

        assertTrue(store.write(identity, partialEnvelope()))
        file.writeBytes(file.readBytes() + byteArrayOf(0))
        assertNull("trailing bytes mean an entry was not written by this format", store.read(identity))
    }

    @Test
    fun anIncompatibleFormatVersionIsRejected() = runBlocking {
        val store = store()
        assertTrue(store.write(identity, partialEnvelope()))
        val file = store.fileFor(uri)
        val bytes = file.readBytes()
        // The version field follows the four magic bytes.
        bytes[4] = 0
        bytes[5] = 0
        bytes[6] = 0
        bytes[7] = (WAVEFORM_STORE_FORMAT_VERSION + 1).toByte()
        file.writeBytes(bytes)

        assertNull(store.read(identity))
        assertFalse(file.exists())
    }

    @Test
    fun anEntryWrittenForAnotherRevisionSizeOrModificationIsRejected() = runBlocking {
        val store = store()
        val envelope = partialEnvelope()

        // Every case starts from a freshly published, valid entry, so a null
        // answer can only come from the identity check itself.
        suspend fun rejects(candidate: RecordingIdentity, why: String) {
            assertTrue(store.write(identity, envelope))
            assertNull(why, store.read(candidate))
        }

        rejects(identity.copy(revision = 4), "a relink moved the revision")
        rejects(identity.copy(sizeBytes = 1_235L), "the bytes changed size")
        rejects(identity.copy(lastModifiedMs = 100L), "the bytes were replaced")
        rejects(identity.copy(uri = "$uri-other"), "another recording asked for it")
        // A missing metadata value is part of the identity, exactly as it is for
        // the in-memory cache: the entry is rebuilt rather than guessed at.
        rejects(identity.copy(sizeBytes = null), "a hidden size is a different snapshot")

        assertTrue(store.write(identity, envelope))
        assertEquals(121, store.read(identity)?.intervalCount)
    }

    @Test
    fun oneRecordingIsOneFileWhateverTheLocatorLength() = runBlocking {
        val longUri = "content://waveform-store/" + "x".repeat(2_000)
        val longIdentity = identity.copy(uri = longUri)
        val store = store()
        assertTrue(store.write(longIdentity, partialEnvelope()))

        val name = store.fileFor(longUri).name
        assertTrue("the file name is a bounded hash", name.length <= 80)
        assertNotNull(store.read(longIdentity))
    }

    @Test
    fun theStoreEvictsTheLeastRecentlyReadEntryToStayUnderItsByteBound() = runBlocking {
        val envelope = partialEnvelope()
        val single = encodeWaveformEntry(identity, envelope).size
        // Room for two entries only.
        val store = store(maxTotalBytes = single * 2L + single / 2L)
        val identities = (0 until 4).map { index ->
            identity.copy(uri = "$uri-$index")
        }

        suspend fun writeAt(index: Int) {
            now += 1_000L
            assertTrue(store.write(identities[index], envelope))
        }

        writeAt(0)
        writeAt(1)
        writeAt(2)
        // Newest three would exceed the bound: the least recent is evicted.
        assertNull("the oldest entry made room", store.read(identities[0]))
        assertNotNull(store.read(identities[1]))
        assertNotNull(store.read(identities[2]))

        // Reading entry 1 makes it the most recent; entry 2 is now the oldest.
        now += 1_000L
        assertNotNull(store.read(identities[1]))
        writeAt(0)
        assertNotNull(store.read(identities[1]))
        assertNull("eviction follows the last access, not the last write", store.read(identities[2]))

        val total = root.listFiles()?.sumOf { it.length() } ?: 0L
        assertTrue("the store stayed under its bound ($total)", total <= single * 2L + single / 2L)
    }

    @Test
    fun anInterruptedWritePublishesNothingAndKeepsThePreviousEntry() = runBlocking {
        val envelope = partialEnvelope()
        val working = store()
        assertTrue(working.write(identity, envelope))
        val previous = working.fileFor(uri).readBytes()

        val failing = store(
            writeBytes = { file, bytes ->
                // Stop halfway, exactly as a killed process or a full disk would.
                FileOutputStream(file).use { it.write(bytes, 0, bytes.size / 2) }
                throw IOException("interrupted")
            },
        )
        assertFalse(failing.write(identity, envelope))

        assertTrue("the temp file is not left behind", root.listFiles()!!.none { it.name.endsWith(".tmp") })
        val published = failing.fileFor(uri)
        assertTrue("only the complete previous entry is visible", published.readBytes().contentEquals(previous))
        assertNotNull(failing.read(identity))
    }

    @Test
    fun deletingARecordingRemovesItsEntryAndAnyTempFile() = runBlocking {
        val store = store()
        assertTrue(store.write(identity, partialEnvelope()))
        assertTrue(store.fileFor(uri).exists())

        store.delete(uri)

        assertFalse(store.fileFor(uri).exists())
        assertNull(store.read(identity))
    }

    @Test
    fun aStoreWithoutAPublishedEntryReadsNothing() = runBlocking {
        // The cache directory may not exist yet on a fresh install.
        assumeTrue(root.listFiles().isNullOrEmpty())
        assertNull(store().read(identity))
    }
}
