package com.lyricautopsy.app.library

import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Ticket 22: *which recording* a prepared envelope belongs to.
 *
 * The locator alone is not an identity: a relink may keep the same URI and the
 * same duration while the bytes behind it become different audio. The revision
 * counter is bumped on every successful relink (see
 * [WaveformRevisionStore]) and the size/modification snapshot catches a file
 * replaced outside the app. Metadata may be missing (a provider is allowed to
 * hide it); that is not a failure, it only weakens the snapshot.
 */
data class RecordingIdentity(
    val uri: String,
    val revision: Int,
    val sizeBytes: Long? = null,
    val lastModifiedMs: Long? = null,
)

/** Ticket 22: whatever size/modified metadata the provider is willing to give. */
data class RecordingMetadata(
    val sizeBytes: Long? = null,
    val lastModifiedMs: Long? = null,
)

/** Ticket 22: can the recording be opened *now*, and what does it look like? */
sealed interface RecordingAccess {
    data class Accessible(val metadata: RecordingMetadata = RecordingMetadata()) : RecordingAccess

    /** Permission revoked, document gone, or the provider refuses to open it. */
    data object Unavailable : RecordingAccess
}

/**
 * Ticket 22: the one place that decides whether a prepared envelope may be
 * reused. Production uses [AndroidRecordingAccessProbe]; previews and tests
 * that inject only a [PracticeWaveformLoader] keep
 * [RecordingAccessProbe.TRUST_LOADER], so the loader itself stays the access
 * signal and nothing here can turn a working fake into a fallback.
 */
fun interface RecordingAccessProbe {
    suspend fun access(uri: String): RecordingAccess

    companion object {
        /** Ticket 22: trusts the loader (test/preview default, never production). */
        val TRUST_LOADER: RecordingAccessProbe = RecordingAccessProbe {
            RecordingAccess.Accessible(RecordingMetadata())
        }
    }
}

/**
 * Ticket 22: a small, local, offline revision counter per recording.
 *
 * [bump] is called on **every** successful relink, including a relink that
 * keeps the same URI and duration, so the next preparation cannot reuse an
 * envelope derived from the previous bytes. Nothing here is exported or
 * backed up beyond the app's own preferences file.
 */
interface WaveformRevisionStore {
    fun revisionOf(uri: String): Int

    /** Increments and returns the new revision for [uri]. */
    fun bump(uri: String): Int
}

/** Ticket 22: test/preview store; production persists through SharedPreferences. */
class InMemoryWaveformRevisionStore : WaveformRevisionStore {
    private val revisions = mutableMapOf<String, Int>()

    override fun revisionOf(uri: String): Int = synchronized(revisions) {
        revisions[uri] ?: 0
    }

    override fun bump(uri: String): Int = synchronized(revisions) {
        val next = (revisions[uri] ?: 0) + 1
        revisions[uri] = next
        next
    }
}

/** Ticket 22: file name of the revision preferences; never an exported store. */
const val WAVEFORM_REVISIONS_PREFS_NAME = "practice_waveform_revisions"

/** Ticket 22: SharedPreferences-backed [WaveformRevisionStore]. */
class SharedPreferencesWaveformRevisionStore(
    private val prefs: SharedPreferences,
) : WaveformRevisionStore {

    override fun revisionOf(uri: String): Int = prefs.getInt(key(uri), 0)

    override fun bump(uri: String): Int {
        val next = revisionOf(uri) + 1
        // commit(), not apply(): a relink's revision must be on disk before the
        // next decode can read it back.
        prefs.edit().putInt(key(uri), next).commit()
        return next
    }

    private fun key(uri: String): String = "revision:$uri"
}

/** Ticket 22: production store over the app's private preferences. */
fun sharedPreferencesWaveformRevisionStore(context: Context): WaveformRevisionStore =
    SharedPreferencesWaveformRevisionStore(
        context.getSharedPreferences(WAVEFORM_REVISIONS_PREFS_NAME, Context.MODE_PRIVATE),
    )

/**
 * Ticket 22 / P20: real access and metadata through the platform.
 *
 * Opening the document is the access check: a revoked SAF grant or a deleted
 * file fails here, and the peaks derived from it are hidden. Size and last
 * modified time come from the provider when it publishes them
 * (`OpenableColumns.SIZE`, `DocumentsContract.Document.COLUMN_LAST_MODIFIED`)
 * and from the file itself for `file:` URIs; a provider that hides both still
 * yields [RecordingAccess.Accessible] with an empty snapshot.
 */
class AndroidRecordingAccessProbe(
    private val context: Context,
) : RecordingAccessProbe {

    override suspend fun access(uri: String): RecordingAccess = withContext(Dispatchers.IO) {
        val parsed = Uri.parse(uri)
        val descriptor = try {
            context.contentResolver.openFileDescriptor(parsed, "r")
        } catch (_: Exception) {
            null
        } ?: return@withContext RecordingAccess.Unavailable
        descriptor.use {
            var sizeBytes = it.statSize.takeIf { size -> size >= 0L }
            var lastModifiedMs: Long? = null
            runCatching {
                context.contentResolver.query(parsed, METADATA_COLUMNS, null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            sizeBytes = cursor.longOrNull(OpenableColumns.SIZE) ?: sizeBytes
                            lastModifiedMs = cursor.longOrNull(
                                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                            )
                        }
                    }
            }
            if (parsed.scheme == "file") {
                val path = parsed.path
                if (path != null) {
                    val file = File(path)
                    if (sizeBytes == null && file.exists()) {
                        sizeBytes = file.length().takeIf { length -> length >= 0L }
                    }
                    if (lastModifiedMs == null) {
                        lastModifiedMs = file.lastModified().takeIf { time -> time > 0L }
                    }
                }
            }
            RecordingAccess.Accessible(
                RecordingMetadata(sizeBytes = sizeBytes, lastModifiedMs = lastModifiedMs),
            )
        }
    }

    private fun Cursor.longOrNull(column: String): Long? {
        val index = getColumnIndex(column)
        if (index < 0 || isNull(index)) return null
        return runCatching { getLong(index) }.getOrNull()
    }

    private companion object {
        val METADATA_COLUMNS = arrayOf(
            OpenableColumns.SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
    }
}

/** Ticket 22: how many whole envelopes stay in memory (3 × ~1 MB at most). */
const val DEFAULT_WAVEFORM_CACHE_ENTRIES = 3

/**
 * Ticket 22 / P17, P19, P20: the one preparation seam every practice context
 * shares.
 *
 * A single envelope is decoded once per [RecordingIdentity] and then reused by
 * every lyric line, lexeme occurrence and revealed review answer that opens the
 * same recording, so switching lines never restarts a full decode. Concurrent
 * requests for one identity join the same job instead of starting a second one.
 *
 * Lifecycle rules this class owns:
 * - access is rechecked before a cached envelope is handed out, so a revoked
 *   grant shows a fallback instead of stale peaks;
 * - the revision/metadata snapshot decides identity, so a relinked recording is
 *   never served from the old envelope;
 * - superseded work is cancelled and its late result is dropped by a per-URI
 *   generation counter, so an old decode can never draw over a newer identity;
 *   a decode for another recording is left alone, because a revealed answer can
 *   show several songs and each card must still receive its own peaks.
 *
 * The repository never starts playback and never seeks the main player: it only
 * derives peaks, so choosing another song elsewhere cannot move audio.
 *
 * Ticket 23 / P19, P20: peaks also survive the process. When a [store] is
 * supplied, a preparation reads the recording's stored envelope before decoding
 * and publishes a fresh decode back to it, so reopening an accessible recording
 * after a restart shows peaks without decoding again. The store is disposable:
 * the access probe still runs first (a revoked grant can never be answered from
 * the cache), and anything the store cannot validate is rebuilt.
 */
class PracticeWaveformRepository(
    private val loader: PracticeWaveformLoader,
    private val revisions: WaveformRevisionStore = InMemoryWaveformRevisionStore(),
    private val probe: RecordingAccessProbe = RecordingAccessProbe.TRUST_LOADER,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val cacheCapacity: Int = DEFAULT_WAVEFORM_CACHE_ENTRIES,
    /** Ticket 23: null keeps this repository memory-only, as it was before the ticket. */
    private val store: WaveformEnvelopeStore? = null,
) : PracticeWaveformLoader {

    private class PreparedJob(
        val identity: RecordingIdentity,
        val generation: Long,
        val result: CompletableDeferred<PracticeWaveformLoadResult>,
        val work: Job,
    )

    private val lock = Any()
    private val cache = LinkedHashMap<RecordingIdentity, WaveformEnvelope>(cacheCapacity, 0.75f, true)

    /**
     * Ticket 22: a broken recording is prepared once too. Without this, the
     * background preparation of a failing source and the editor's own demand
     * would each start a decode for the same bytes. The entry dies with
     * [dropPrepared] (relink, revocation repair, explicit invalidation), so a
     * replacement recording is never refused because the old one failed.
     */
    private val failures =
        LinkedHashMap<RecordingIdentity, WaveformFailure>(cacheCapacity, 0.75f, true)
    private val jobs = mutableMapOf<String, PreparedJob>()
    private val generations = mutableMapOf<String, Long>()
    private val _changes = MutableStateFlow(0L)

    /**
     * Ticket 22: bumps after a relink invalidates prepared peaks, so an open
     * editor re-prepares on its own instead of keeping the old envelope.
     */
    val changes: StateFlow<Long> = _changes.asStateFlow()

    /** Ticket 22 observability seam: how many whole envelopes are retained. */
    val cachedEnvelopeCount: Int
        get() = synchronized(lock) { cache.size }

    /**
     * Ticket 22, P19: prepare [uri] in the background when the learner's
     * preferred editor is [PracticeLayout.WAVEFORM]. Any other layout waits for
     * the editor to demand peaks, so a compact-only learner never pays for a
     * decode.
     */
    fun prewarm(uri: String?, layout: PracticeLayout) {
        if (layout != PracticeLayout.WAVEFORM) return
        val source = uri?.takeIf { it.isNotBlank() } ?: return
        scope.launch { load(source) }
    }

    /**
     * Ticket 22: reuse the prepared envelope for [uri], or prepare it once and
     * share the work. A cached envelope is only handed out after the access
     * probe confirms the recording is still readable.
     */
    override suspend fun load(uri: String): PracticeWaveformLoadResult = prepare(uri)

    /**
     * Ticket 22 + ticket 21: the editor's entry point. Waits on the shared
     * decode with the ticket 21 wording and stalled bound, so a slow decode
     * still reports "still coming" and a wedged one releases its codec. Only
     * the *wait* is owned by the caller; cancelling it (another line, layout or
     * screen) leaves the shared decode running for the next context.
     */
    suspend fun prepare(
        uri: String,
        onContinuedLoading: () -> Unit = {},
    ): PracticeWaveformLoadResult {
        val identity = identityOf(uri)
            ?: return PracticeWaveformLoadResult.Failed(WaveformFailure.ACCESS_REVOKED)
        synchronized(lock) { cache[identity] }?.let { envelope ->
            return PracticeWaveformLoadResult.Ready(envelope)
        }
        synchronized(lock) { failures[identity] }?.let { failure ->
            return PracticeWaveformLoadResult.Failed(failure)
        }
        val job = jobFor(identity)
        return try {
            withTimeout(WAVEFORM_STALLED_TIMEOUT_MS) {
                coroutineScope {
                    val notice = launch {
                        delay(WAVEFORM_CONTINUED_LOADING_MS)
                        onContinuedLoading()
                    }
                    try {
                        job.result.await()
                    } finally {
                        notice.cancel()
                    }
                }
            }
        } catch (timedOut: TimeoutCancellationException) {
            // A decoder that never answers is abandoned so its codec and
            // extractor are released instead of living for the whole process.
            abandon(job)
            PracticeWaveformLoadResult.Failed(WaveformFailure.TIMED_OUT)
        } catch (cancelled: CancellationException) {
            throw cancelled
        }
    }

    /**
     * Ticket 22: the recording behind [uri] was replaced even though its
     * locator may be unchanged. The revision moves forward on every successful
     * relink, so the identity can never match the previous envelope again.
     */
    fun onRecordingRelinked(uri: String) {
        revisions.bump(uri)
        dropPrepared(uri)
    }

    /**
     * Ticket 22: forget prepared peaks for [uri] without moving its revision —
     * the recording itself is unchanged (e.g. an explicit cache clear). Ticket
     * 23: the stored envelope for [uri] is dropped too.
     */
    fun invalidate(uri: String) {
        dropPrepared(uri)
    }

    /** Ticket 22: the identity currently on disk/URI for [uri], or null if unreadable. */
    suspend fun identityOf(uri: String): RecordingIdentity? {
        val access = probe.access(uri)
        if (access !is RecordingAccess.Accessible) return null
        return RecordingIdentity(
            uri = uri,
            revision = revisions.revisionOf(uri),
            sizeBytes = access.metadata.sizeBytes,
            lastModifiedMs = access.metadata.lastModifiedMs,
        )
    }

    private suspend fun jobFor(identity: RecordingIdentity): PreparedJob {
        synchronized(lock) {
            jobs[identity.uri]?.takeIf { it.identity == identity }?.let { return it }
            val generation = (generations[identity.uri] ?: 0L) + 1L
            generations[identity.uri] = generation
            val result = CompletableDeferred<PracticeWaveformLoadResult>()
            val work = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val loaded = prepareEnvelope(identity, generation)
                    result.complete(loaded)
                } catch (cancelled: CancellationException) {
                    result.cancel(cancelled)
                    throw cancelled
                } catch (_: Exception) {
                    result.complete(
                        PracticeWaveformLoadResult.Failed(WaveformFailure.DECODE_FAILED),
                    )
                } finally {
                    synchronized(lock) {
                        if (jobs[identity.uri]?.generation == generation) {
                            jobs.remove(identity.uri)
                        }
                    }
                }
            }
            val job = PreparedJob(identity, generation, result, work)
            jobs[identity.uri] = job
            work.start()
            return job
        }
    }

    /**
     * Ticket 23 / P19: the shared preparation behind one job.
     *
     * The stored envelope is consulted first — the identity, and therefore the
     * recording's current accessibility, was already confirmed by [identityOf]
     * before this job existed — so a restart reopens the passage without
     * touching the decoder. Only a miss decodes, and only a decode publishes, so
     * a cache hit never rewrites what it just read.
     */
    private suspend fun prepareEnvelope(
        identity: RecordingIdentity,
        generation: Long,
    ): PracticeWaveformLoadResult {
        val stored = storedEnvelope(identity)
        val loaded = if (stored != null) {
            PracticeWaveformLoadResult.Ready(stored)
        } else {
            loader.load(identity.uri)
        }
        if (!isCurrent(identity.uri, generation)) return loaded
        synchronized(lock) {
            when (loaded) {
                is PracticeWaveformLoadResult.Ready -> {
                    failures.remove(identity)
                    cache[identity] = loaded.envelope
                    trim(cache)
                }
                is PracticeWaveformLoadResult.Failed -> {
                    failures[identity] = loaded.failure
                    trim(failures)
                }
            }
        }
        if (stored == null && loaded is PracticeWaveformLoadResult.Ready) {
            publish(identity, loaded.envelope, generation)
        }
        return loaded
    }

    /**
     * Ticket 23: a stored envelope for exactly this identity, or null. Reading
     * is never allowed to fail a preparation: a cache that cannot be read is
     * simply a cache miss that the decoder answers.
     */
    private suspend fun storedEnvelope(identity: RecordingIdentity): WaveformEnvelope? {
        val store = store ?: return null
        return try {
            store.read(identity)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Ticket 23 / P20: publish a fresh decode, but never stale peaks.
     *
     * A superseded job (a relink bumped this recording's generation) stores
     * nothing. A relink that lands *while* the write runs is caught afterwards:
     * the entry just written describes the previous bytes, so it is dropped
     * again. Dropping is always safe — the worst case is one rebuild — whereas
     * keeping it would show peaks of audio that is no longer there. A write that
     * fails leaves the in-memory envelope untouched and is not reported to the
     * editor: peaks are disposable, the draft is not.
     */
    private suspend fun publish(
        identity: RecordingIdentity,
        envelope: WaveformEnvelope,
        generation: Long,
    ) {
        val store = store ?: return
        if (!isCurrent(identity.uri, generation)) return
        val published = try {
            store.write(identity, envelope)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (published && !isCurrent(identity.uri, generation)) {
            deleteStored(identity.uri)
        }
    }

    /** Ticket 23: drops a stored entry off the caller's thread; a miss is harmless. */
    private fun deleteStored(uri: String) {
        val store = store ?: return
        scope.launch {
            try {
                store.delete(uri)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Unit
            }
        }
    }

    /** Ticket 22: a superseded decode's late result is never published. */
    private fun isCurrent(uri: String, generation: Long): Boolean = synchronized(lock) {
        generations[uri] == generation
    }

    private fun <T> trim(entries: LinkedHashMap<RecordingIdentity, T>) {
        while (entries.size > cacheCapacity) {
            val oldest = entries.keys.firstOrNull() ?: return
            entries.remove(oldest)
        }
    }

    private fun abandon(job: PreparedJob) {
        job.work.cancel()
        job.result.cancel()
        synchronized(lock) {
            if (jobs[job.identity.uri]?.generation == job.generation) {
                jobs.remove(job.identity.uri)
            }
        }
    }

    private fun dropPrepared(uri: String) {
        val stale = synchronized(lock) {
            generations[uri] = (generations[uri] ?: 0L) + 1L
            cache.keys.removeAll { it.uri == uri }
            failures.keys.removeAll { it.uri == uri }
            jobs.remove(uri)
        }
        stale?.work?.cancel()
        stale?.result?.cancel()
        _changes.value = _changes.value + 1L
        // Ticket 23: the stored entry goes with the in-memory one, so a relinked
        // or explicitly cleared recording cannot be answered from the cache.
        deleteStored(uri)
    }

    /** Ticket 22: one prepared envelope for [uri] regardless of identity (tests). */
    suspend fun preparedEnvelope(uri: String): WaveformEnvelope? {
        val identity = identityOf(uri) ?: return null
        if (!currentCoroutineContext().isActive) return null
        return synchronized(lock) { cache[identity] }
    }
}
