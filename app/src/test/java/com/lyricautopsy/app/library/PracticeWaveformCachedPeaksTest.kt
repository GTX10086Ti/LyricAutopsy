package com.lyricautopsy.app.library

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Ticket 23 / P19, P20: a second repository over the same cache directory — the
 * shape of a process restart — opens the passage with no decoder call, a
 * damaged or out-of-date entry is rebuilt, a failed write is invisible to the
 * editor, and a relink never leaves the previous bytes' peaks behind.
 *
 * Every wait is a coroutine gate or a bounded yield loop: no sleeps and no
 * wall-clock assertions.
 */
class PracticeWaveformCachedPeaksTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val uri = "content://waveform-cache/song"
    private val identityMetadata = RecordingMetadata(sizeBytes = 4_000L, lastModifiedMs = 10L)

    private fun envelope(impulseMs: Long, durationMs: Long = 18_000L): WaveformEnvelope {
        val count = (durationMs / WAVEFORM_INTERVAL_MS).toInt()
        val peaks = FloatArray(count)
        peaks[(impulseMs / WAVEFORM_INTERVAL_MS).toInt().coerceIn(0, count - 1)] = 1f
        return WaveformEnvelope(peaks, WAVEFORM_INTERVAL_MS, count.toLong() * WAVEFORM_INTERVAL_MS)
    }

    private fun fileStore(): FileWaveformEnvelopeStore =
        FileWaveformEnvelopeStore(folder.newFolder("waveform-cache"))

    private fun repository(
        loader: PracticeWaveformLoader,
        store: WaveformEnvelopeStore?,
        revisions: WaveformRevisionStore = InMemoryWaveformRevisionStore(),
        scope: CoroutineScope,
    ): PracticeWaveformRepository = PracticeWaveformRepository(
        loader = loader,
        revisions = revisions,
        probe = RecordingAccessProbe {
            RecordingAccess.Accessible(identityMetadata)
        },
        scope = scope,
        store = store,
    )

    private fun ready(result: PracticeWaveformLoadResult): WaveformEnvelope {
        assertTrue("expected peaks, got $result", result is PracticeWaveformLoadResult.Ready)
        return (result as PracticeWaveformLoadResult.Ready).envelope
    }

    private suspend fun awaitUntil(what: String, condition: () -> Boolean) {
        repeat(4_000) {
            if (condition()) return
            yield()
        }
        throw AssertionError("never observed $what")
    }

    /** Answers at once; a decode that must not happen shows up as a call. */
    private class CountingLoader(
        private val envelope: WaveformEnvelope,
    ) : PracticeWaveformLoader {
        val calls = mutableListOf<String>()

        override suspend fun load(uri: String): PracticeWaveformLoadResult {
            calls += uri
            return PracticeWaveformLoadResult.Ready(envelope)
        }
    }

    /** One gate per decode, so the test decides when a result exists. */
    private class GatedLoader : PracticeWaveformLoader {
        private val gates = mutableListOf<CompletableDeferred<WaveformEnvelope>>()
        private val started = mutableListOf<CompletableDeferred<Unit>>()
        val calls = mutableListOf<String>()

        fun release(index: Int, envelope: WaveformEnvelope) = gates[index].complete(envelope)

        suspend fun awaitStart(index: Int) {
            while (true) {
                val signal = synchronized(gates) { started.getOrNull(index) }
                if (signal != null) {
                    signal.await()
                    return
                }
                yield()
            }
        }

        override suspend fun load(uri: String): PracticeWaveformLoadResult {
            val gate: CompletableDeferred<WaveformEnvelope>
            val start = CompletableDeferred<Unit>()
            synchronized(gates) {
                calls += uri
                gate = CompletableDeferred<WaveformEnvelope>().also { gates += it }
                started += start
            }
            start.complete(Unit)
            return try {
                PracticeWaveformLoadResult.Ready(gate.await())
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
    }

    /** A store whose write can be held open across a relink. */
    private class GatedStore : WaveformEnvelopeStore {
        val writeStarted = CompletableDeferred<Unit>()
        private val released = CompletableDeferred<Unit>()
        private val published = mutableListOf<RecordingIdentity>()
        private val deleted = mutableListOf<String>()
        private val readable = mutableMapOf<RecordingIdentity, WaveformEnvelope>()

        fun releaseWrite() = released.complete(Unit)

        fun publishedEntries(): List<RecordingIdentity> = synchronized(readable) { published.toList() }

        fun deletedUris(): List<String> = synchronized(readable) { deleted.toList() }

        override suspend fun read(identity: RecordingIdentity): WaveformEnvelope? =
            synchronized(readable) { readable[identity] }

        override suspend fun write(identity: RecordingIdentity, envelope: WaveformEnvelope): Boolean {
            writeStarted.complete(Unit)
            // The write outlives the relink: the entry still lands on disk, and
            // only the repository's staleness check can reject it.
            withContext(NonCancellable) { released.await() }
            synchronized(readable) {
                published += identity
                readable[identity] = envelope
            }
            return true
        }

        override suspend fun delete(uri: String) {
            synchronized(readable) {
                deleted += uri
                readable.keys.removeAll { it.uri == uri }
            }
        }
    }

    @Test
    fun aRestartedRepositoryOpensTheStoredPeaksWithoutDecoding() = runBlocking {
        val root = folder.newFolder("restart")
        val firstLoader = CountingLoader(envelope(impulseMs = 7_000L))
        val first = repository(firstLoader, FileWaveformEnvelopeStore(root), scope = this)
        val original = ready(first.prepare(uri))
        assertEquals(1, firstLoader.calls.size)

        // A process restart: a new repository and a new store object over the
        // same cache directory, and a loader that must never be asked.
        val restartLoader = CountingLoader(envelope(impulseMs = 1_000L))
        val restarted = repository(restartLoader, FileWaveformEnvelopeStore(root), scope = this)
        val reopened = ready(restarted.prepare(uri))

        assertTrue("a restart performs no decode", restartLoader.calls.isEmpty())
        assertEquals(original.intervalMs, reopened.intervalMs)
        assertEquals(original.durationMs, reopened.durationMs)
        assertEquals("the reopened passage matches the original peaks", 700, loudInterval(reopened))
        assertEquals(700, loudInterval(original))

        // A line switch and a lexeme context ask again: still no decode.
        ready(restarted.prepare(uri))
        ready(restarted.load(uri))
        assertTrue(restartLoader.calls.isEmpty())
    }

    private fun loudInterval(envelope: WaveformEnvelope): Int =
        envelope.peaks.indices.maxByOrNull { envelope.peaks[it] } ?: -1

    @Test
    fun anUnreadableStoreIsJustAMiss() = runBlocking {
        val broken = object : WaveformEnvelopeStore {
            override suspend fun read(identity: RecordingIdentity): WaveformEnvelope? =
                throw IllegalStateException("cache directory gone")

            override suspend fun write(identity: RecordingIdentity, envelope: WaveformEnvelope) = true

            override suspend fun delete(uri: String) = Unit
        }
        val loader = CountingLoader(envelope(impulseMs = 2_000L))
        val repository = repository(loader, broken, scope = this)

        assertEquals(200, loudInterval(ready(repository.prepare(uri))))
        assertEquals("the decoder answers the miss", 1, loader.calls.size)
    }

    @Test
    fun aFailedWriteLeavesTheInMemoryPeaksUsableAndReportsNoError() = runBlocking {
        val failing = object : WaveformEnvelopeStore {
            var attempts = 0

            override suspend fun read(identity: RecordingIdentity): WaveformEnvelope? = null

            override suspend fun write(identity: RecordingIdentity, envelope: WaveformEnvelope): Boolean {
                attempts += 1
                throw IllegalStateException("no space left on device")
            }

            override suspend fun delete(uri: String) = Unit
        }
        val loader = CountingLoader(envelope(impulseMs = 3_000L))
        val repository = repository(loader, failing, scope = this)

        val prepared = repository.prepare(uri)
        assertEquals("a write failure must not become a fallback", 300, loudInterval(ready(prepared)))
        assertEquals(1, failing.attempts)
        // The decoded envelope is still the one the editor keeps using.
        assertEquals(300, loudInterval(ready(repository.prepare(uri))))
        assertEquals("the usable peaks were not decoded twice", 1, loader.calls.size)
    }

    @Test
    fun relinkingDuringAPendingWriteRejectsTheStaleEntry() = runBlocking {
        val store = GatedStore()
        val revisions = InMemoryWaveformRevisionStore()
        val loader = GatedLoader()
        val repository = repository(loader, store, revisions, scope = this)
        val oldBytes = envelope(impulseMs = 1_000L)

        val pending = async { repository.prepare(uri) }
        loader.awaitStart(0)
        loader.release(0, oldBytes)
        store.writeStarted.await()

        // P20: the learner relinks the song to different audio at the same URI
        // while the previous peaks are still being written to the cache.
        repository.onRecordingRelinked(uri)
        store.releaseWrite()
        runCatching { pending.await() }

        awaitUntil("the stale entry to be dropped") { store.deletedUris().contains(uri) }
        assertEquals("the write itself carried the old revision", 1, store.publishedEntries().size)
        assertEquals(0, store.publishedEntries().single().revision)
        assertNull(
            "the replaced recording must not read the previous bytes' peaks",
            store.read(RecordingIdentity(uri, revision = 1, sizeBytes = 4_000L, lastModifiedMs = 10L)),
        )

        // The replacement decodes once and is published under its own revision.
        val fresh = async { repository.prepare(uri) }
        loader.awaitStart(1)
        loader.release(1, envelope(impulseMs = 9_000L))
        assertEquals(900, loudInterval(ready(fresh.await())))
        awaitUntil("the replacement entry to be published") { store.publishedEntries().size == 2 }
        assertEquals(1, store.publishedEntries()[1].revision)
        assertFalse(store.deletedUris().isEmpty())
    }

    @Test
    fun aTruncatedEntryIsRebuiltAndRepublished() = runBlocking {
        val root = folder.newFolder("truncated")
        val store = FileWaveformEnvelopeStore(root)
        val loader = CountingLoader(envelope(impulseMs = 5_000L))
        repository(loader, store, scope = this).prepare(uri)
        assertEquals(1, loader.calls.size)

        val file = store.fileFor(uri)
        val complete = file.length()
        file.writeBytes(file.readBytes().copyOf(complete.toInt() / 2))
        assertNull("a truncated entry is not served", store.read(identityOf(uri)))

        val rebuiltLoader = CountingLoader(envelope(impulseMs = 5_000L))
        val restarted = repository(rebuiltLoader, FileWaveformEnvelopeStore(root), scope = this)
        assertEquals(500, loudInterval(ready(restarted.prepare(uri))))
        assertEquals("the damaged entry is rebuilt once", 1, rebuiltLoader.calls.size)
        assertEquals("the rebuilt entry is complete again", complete, store.fileFor(uri).length())
    }

    @Test
    fun anIncompatibleVersionIsRebuilt() = runBlocking {
        val root = folder.newFolder("version")
        val store = FileWaveformEnvelopeStore(root)
        val loader = CountingLoader(envelope(impulseMs = 6_000L))
        repository(loader, store, scope = this).prepare(uri)

        val file = store.fileFor(uri)
        val bytes = file.readBytes()
        bytes[4] = 0
        bytes[5] = 0
        bytes[6] = 1
        bytes[7] = 9
        file.writeBytes(bytes)
        assertNull(store.read(identityOf(uri)))

        val rebuiltLoader = CountingLoader(envelope(impulseMs = 6_000L))
        val restarted = repository(rebuiltLoader, FileWaveformEnvelopeStore(root), scope = this)
        assertEquals(600, loudInterval(ready(restarted.prepare(uri))))
        assertEquals(1, rebuiltLoader.calls.size)
        val reopened = FileWaveformEnvelopeStore(root).read(identityOf(uri))
        assertNotNull("the entry was republished at the current version", reopened)
    }

    @Test
    fun invalidatingARecordingDeletesItsStoredEntry() = runBlocking {
        val store = fileStore()
        val loader = CountingLoader(envelope(impulseMs = 1_500L))
        val repository = repository(loader, store, scope = this)
        repository.prepare(uri)
        assertNotNull(store.read(identityOf(uri)))

        repository.invalidate(uri)

        awaitUntil("the entry to be deleted") { !store.fileFor(uri).exists() }
        assertNull(store.read(identityOf(uri)))
    }

    private suspend fun identityOf(uri: String): RecordingIdentity = RecordingIdentity(
        uri = uri,
        revision = 0,
        sizeBytes = identityMetadata.sizeBytes,
        lastModifiedMs = identityMetadata.lastModifiedMs,
    )

    @Test
    fun aRepositoryWithoutAStoreStaysMemoryOnly() = runBlocking {
        val loader = CountingLoader(envelope(impulseMs = 1_000L))
        val repository = repository(loader, store = null, scope = this)
        ready(repository.prepare(uri))
        ready(repository.prepare(uri))
        assertEquals(1, loader.calls.size)
        assertEquals(1, repository.cachedEnvelopeCount)
        assertEquals(1, loader.calls.size)
        assertFalse(File(folder.root, WAVEFORM_CACHE_DIR_NAME).exists())
    }
}
