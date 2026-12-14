package com.lyricautopsy.app.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 22 / P17, P19, P20: one preparation per recording identity, reused by
 * every context; a new identity (relink, replaced bytes, revoked access) can
 * never be answered with the previous envelope.
 *
 * Everything here is driven by controlled gates and an in-memory probe — no
 * sleeping, no real clock, no real decoder.
 */
class PracticeWaveformRepositoryTest {

    private val uri = "content://waveform-test/song"

    /** A recording with one impulse at [impulseMs], so envelopes are distinguishable. */
    private fun envelope(impulseMs: Long, durationMs: Long = 4_000L): WaveformEnvelope {
        val intervalCount = (durationMs / WAVEFORM_INTERVAL_MS).toInt()
        val peaks = FloatArray(intervalCount)
        peaks[(impulseMs / WAVEFORM_INTERVAL_MS).toInt().coerceIn(0, intervalCount - 1)] = 1f
        return WaveformEnvelope(
            peaks = peaks,
            intervalMs = WAVEFORM_INTERVAL_MS,
            durationMs = intervalCount.toLong() * WAVEFORM_INTERVAL_MS,
        )
    }

    /** Ticket 22: what the platform can see of a recording at one instant. */
    private class FakeProbe : RecordingAccessProbe {
        var access: RecordingAccess = RecordingAccess.Accessible(
            RecordingMetadata(sizeBytes = 1_000L, lastModifiedMs = 50L),
        )
        var checks = 0

        override suspend fun access(uri: String): RecordingAccess {
            checks += 1
            return access
        }
    }

    /**
     * Ticket 22: one gate per decode, so a test decides exactly when a result
     * exists. A cancelled decode records itself, which is how the "superseded
     * work is cancelled promptly" checks observe the codec release.
     */
    private class GatedLoader : PracticeWaveformLoader {
        private val gates = mutableListOf<CompletableDeferred<WaveformEnvelope>>()
        private val started = mutableListOf<CompletableDeferred<Unit>>()
        val calls = mutableListOf<String>()
        val cancelled = mutableListOf<String>()

        fun callCount(): Int = synchronized(gates) { calls.size }

        fun release(index: Int, envelope: WaveformEnvelope) {
            gates[index].complete(envelope)
        }

        /** Waits until decode [index] exists and has begun. */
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
            } catch (cancelledByCaller: CancellationException) {
                synchronized(gates) { cancelled += uri }
                throw cancelledByCaller
            }
        }
    }

    private fun repository(
        loader: PracticeWaveformLoader,
        probe: RecordingAccessProbe = FakeProbe(),
        revisions: WaveformRevisionStore = InMemoryWaveformRevisionStore(),
        scope: CoroutineScope,
        cacheCapacity: Int = DEFAULT_WAVEFORM_CACHE_ENTRIES,
    ): PracticeWaveformRepository = PracticeWaveformRepository(
        loader = loader,
        revisions = revisions,
        probe = probe,
        scope = scope,
        cacheCapacity = cacheCapacity,
    )

    private fun ready(result: PracticeWaveformLoadResult): WaveformEnvelope {
        assertTrue("expected a prepared envelope, got $result", result is PracticeWaveformLoadResult.Ready)
        return (result as PracticeWaveformLoadResult.Ready).envelope
    }

    @Test
    fun oneDecodeIsSharedByRepeatedAndConcurrentRequests() = runBlocking {
        val loader = GatedLoader()
        val repository = repository(loader, scope = this)
        val expected = envelope(impulseMs = 1_000L)

        val first = async { repository.prepare(uri) }
        loader.awaitStart(0)
        // Two more contexts ask for the same recording while it decodes: they
        // join the one job instead of starting a second decode (P19).
        val second = async { repository.load(uri) }
        val third = async { repository.prepare(uri) }
        loader.release(0, expected)

        assertTrue(ready(first.await()) === expected)
        assertTrue(ready(second.await()) === expected)
        assertTrue(ready(third.await()) === expected)
        assertEquals(1, loader.callCount())

        // After completion the envelope is answered from memory, no decode.
        assertTrue(ready(repository.load(uri)) === expected)
        assertEquals(1, loader.callCount())
        assertEquals(1, repository.cachedEnvelopeCount)
    }

    @Test
    fun cancellingTheWaitKeepsTheSharedDecodeForTheNextContext() = runBlocking {
        val loader = GatedLoader()
        val repository = repository(loader, scope = this)
        val expected = envelope(impulseMs = 1_500L)

        val abandoned = async { repository.prepare(uri) }
        loader.awaitStart(0)
        // Switching lyric line or layout disposes the waiting editor only.
        abandoned.cancelAndJoin()
        assertTrue("a disposed caller must not cancel the shared decode", loader.cancelled.isEmpty())

        val next = async { repository.prepare(uri) }
        loader.release(0, expected)
        assertTrue(ready(next.await()) === expected)
        assertEquals("the next context reuses the decode already running", 1, loader.callCount())
    }

    @Test
    fun aChangedRevisionLocatorSizeOrModificationStartsANewDecode() = runBlocking {
        val loader = GatedLoader()
        val probe = FakeProbe()
        val revisions = InMemoryWaveformRevisionStore()
        val repository = repository(loader, probe, revisions, scope = this)

        suspend fun prepareAndRelease(impulseMs: Long): WaveformEnvelope {
            val call = loader.callCount()
            val result = async { repository.prepare(uri) }
            loader.awaitStart(call)
            val prepared = envelope(impulseMs)
            loader.release(call, prepared)
            return ready(result.await())
        }

        val original = prepareAndRelease(1_000L)
        // Same identity: reused, no new decode.
        assertTrue(ready(repository.load(uri)) === original)
        assertEquals(1, loader.callCount())

        // 1) A relink that keeps the same URI and duration (P20).
        revisions.bump(uri)
        val relinked = prepareAndRelease(2_000L)
        assertEquals(2, loader.callCount())
        assertTrue("the relinked recording is not served from the old envelope", relinked !== original)
        assertTrue(ready(repository.load(uri)) === relinked)

        // 2) The bytes changed: only the size snapshot differs.
        probe.access = RecordingAccess.Accessible(
            RecordingMetadata(sizeBytes = 2_000L, lastModifiedMs = 50L),
        )
        val resized = prepareAndRelease(3_000L)
        assertEquals(3, loader.callCount())
        assertTrue(ready(repository.load(uri)) === resized)

        // 3) Only the modification time differs.
        probe.access = RecordingAccess.Accessible(
            RecordingMetadata(sizeBytes = 2_000L, lastModifiedMs = 90L),
        )
        val touched = prepareAndRelease(3_500L)
        assertEquals(4, loader.callCount())
        assertTrue(ready(repository.load(uri)) === touched)

        // 4) A different locator is a different recording.
        val other = "content://waveform-test/other"
        val otherResult = async { repository.prepare(other) }
        loader.awaitStart(4)
        val otherEnvelope = envelope(500L)
        loader.release(4, otherEnvelope)
        assertTrue(ready(otherResult.await()) === otherEnvelope)
        assertEquals(5, loader.callCount())
        // The newest identities stay available; older ones are evicted.
        assertTrue(ready(repository.load(uri)) === touched)
        assertTrue(ready(repository.load(other)) === otherEnvelope)
        assertEquals(DEFAULT_WAVEFORM_CACHE_ENTRIES, repository.cachedEnvelopeCount)
    }

    @Test
    fun aLateResultFromTheOldBytesIsNotServedForTheRelinkedRecording() = runBlocking {
        val loader = GatedLoader()
        val revisions = InMemoryWaveformRevisionStore()
        val repository = repository(loader, revisions = revisions, scope = this)
        val stale = envelope(impulseMs = 500L)
        val replacement = envelope(impulseMs = 3_000L)

        // The old bytes are decoding when the learner relinks the song.
        val superseded = async { repository.prepare(uri) }
        loader.awaitStart(0)
        revisions.bump(uri)

        val fresh = async { repository.prepare(uri) }
        loader.awaitStart(1)
        assertEquals("the relinked recording is decoded again", 2, loader.callCount())
        loader.release(1, replacement)
        assertTrue(ready(fresh.await()) === replacement)

        // The abandoned decode answers late with peaks of the previous bytes:
        // it must not be the envelope the relinked recording is served from.
        loader.release(0, stale)
        assertTrue(ready(superseded.await()) === stale)
        assertTrue(
            "the late result must not replace the relinked recording's peaks",
            ready(repository.load(uri)) === replacement,
        )
        assertEquals("a late result starts no further decode", 2, loader.callCount())
    }

    @Test
    fun aRelinkCancelsTheDecodeStillRunningForTheOldBytes() = runBlocking {
        val loader = GatedLoader()
        val repository = repository(loader, scope = this)

        val superseded = async { repository.prepare(uri) }
        loader.awaitStart(0)
        // Ticket 22 / P20: a relink supersedes the decode in flight. Its codec
        // is released instead of decoding bytes nobody will show.
        repository.onRecordingRelinked(uri)
        runCatching { superseded.await() }
        while (loader.cancelled.isEmpty()) {
            yield()
        }
        assertTrue(loader.cancelled.contains(uri))
    }

    @Test
    fun revokedAccessHidesPreparedPeaksAndExplainsTheRecording() = runBlocking {
        val loader = GatedLoader()
        val probe = FakeProbe()
        val repository = repository(loader, probe, scope = this)
        val expected = envelope(impulseMs = 2_000L)

        val initial = async { repository.prepare(uri) }
        loader.awaitStart(0)
        loader.release(0, expected)
        assertTrue(ready(initial.await()) === expected)

        // P11/P20: the grant is revoked after the peaks were prepared.
        probe.access = RecordingAccess.Unavailable
        val revoked = repository.load(uri)
        assertEquals(
            "the prepared peaks must not be shown without access",
            WaveformFailure.ACCESS_REVOKED,
            (revoked as PracticeWaveformLoadResult.Failed).failure,
        )
        assertNull("no identity while the recording cannot be opened", repository.identityOf(uri))
        assertNull(repository.preparedEnvelope(uri))
        assertEquals(1, loader.callCount())

        // The same recording becomes readable again: reuse, no second decode.
        probe.access = RecordingAccess.Accessible(
            RecordingMetadata(sizeBytes = 1_000L, lastModifiedMs = 50L),
        )
        assertTrue(ready(repository.load(uri)) === expected)
        assertEquals(1, loader.callCount())
    }

    @Test
    fun aNonWaveformLayoutWaitsForExplicitDemand() = runBlocking {
        val loader = GatedLoader()
        val repository = repository(loader, scope = this)
        val expected = envelope(impulseMs = 1_000L)

        // Compact (and every other layout) never prewarms: the editor asks.
        repository.prewarm(uri, PracticeLayout.COMPACT)
        repository.prewarm(uri, PracticeLayout.WORDS)
        assertEquals(0, loader.callCount())

        // Waveform begins as soon as the song has a playable source.
        repository.prewarm(uri, PracticeLayout.WAVEFORM)
        loader.awaitStart(0)
        loader.release(0, expected)
        // Joining the warmed decode is not a second decode (the launch above
        // belongs to this runBlocking scope, so it has already finished here).
        assertTrue(ready(repository.load(uri)) === expected)
        assertEquals(1, loader.callCount())
        assertNotNull(repository.preparedEnvelope(uri))
    }

    @Test
    fun thePreparedCacheStaysBounded() = runBlocking {
        val loader = GatedLoader()
        val repository = repository(loader, scope = this, cacheCapacity = 2)

        repeat(3) { index ->
            val source = "content://waveform-test/song-$index"
            val result = async { repository.prepare(source) }
            loader.awaitStart(index)
            loader.release(index, envelope(impulseMs = 1_000L * index))
            assertTrue(result.await() is PracticeWaveformLoadResult.Ready)
        }

        assertEquals(3, loader.callCount())
        assertEquals("only the most recent recordings stay in memory", 2, repository.cachedEnvelopeCount)
    }
}
