package com.lyricautopsy.app.library

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.CRC32
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Ticket 23 / P19, P20: the disposable cache of prepared peak envelopes.
 *
 * Peaks are derived data: they can always be rebuilt from the recording, so
 * this store is allowed to drop anything it cannot validate. What it must never
 * do is hand out peaks for bytes they were not derived from — every entry
 * carries the full [RecordingIdentity] from ticket 22 and is rejected unless the
 * caller asks about exactly that recording.
 *
 * The store is local, private app cache storage: never a database table, never
 * an export, never part of a backup (`android:allowBackup="false"` plus
 * `cacheDir`), and never a lyric record or a saved clip.
 */
interface WaveformEnvelopeStore {
    /**
     * Ticket 23: the stored envelope for [identity], or null when there is no
     * complete, compatible entry. Missing, truncated, corrupt, wrongly versioned
     * or foreign entries are removed rather than repaired.
     */
    suspend fun read(identity: RecordingIdentity): WaveformEnvelope?

    /** Ticket 23: publishes [envelope] for [identity]; false when nothing was stored. */
    suspend fun write(identity: RecordingIdentity, envelope: WaveformEnvelope): Boolean

    /** Ticket 23: forgets whatever is stored for [uri], whatever its revision. */
    suspend fun delete(uri: String)
}

/** Ticket 23: private cache directory, one file per recording. */
const val WAVEFORM_CACHE_DIR_NAME = "practice-waveform"

/**
 * Ticket 23: the byte bound of the whole store. Eight minutes of 10 ms peaks is
 * ~96 kB per recording, so 8 MB keeps roughly eighty recordings — far more than
 * a practice session reopens — while staying inside a cache directory the
 * platform may reclaim at any time.
 */
const val DEFAULT_WAVEFORM_STORE_BYTES = 8L * 1024L * 1024L

/** Ticket 23: bumped whenever the on-disk layout below changes. */
internal const val WAVEFORM_STORE_FORMAT_VERSION = 1

/** Ticket 23: extension of a published entry and of its in-flight temp file. */
internal const val WAVEFORM_STORE_FILE_SUFFIX = ".wave"
internal const val WAVEFORM_STORE_TEMP_SUFFIX = ".tmp"

/** Ticket 23: production store over the app's own cache directory. */
fun fileWaveformEnvelopeStore(context: Context): WaveformEnvelopeStore =
    FileWaveformEnvelopeStore(File(context.cacheDir, WAVEFORM_CACHE_DIR_NAME))

/**
 * Ticket 23 / P19: file-backed [WaveformEnvelopeStore].
 *
 * Layout (big-endian, version 1):
 * ```
 * magic   Int   "LAWV"
 * version Int   WAVEFORM_STORE_FORMAT_VERSION
 * intervalMs   Int
 * durationMs   Long
 * intervalCount Int
 * uriLength Int + uri bytes (UTF-8)
 * revision Int
 * size present Byte (+ Long)
 * lastModified present Byte (+ Long)
 * payloadLength Int   (== intervalCount * 2)
 * payloadCrc32  Int
 * payload       intervalCount unsigned 16-bit peaks
 * ```
 *
 * A write encodes the complete entry, writes it to `<hash>.tmp`, syncs it, and
 * only then renames it onto `<hash>.wave`, so a reader never observes a partial
 * entry; an interrupted write leaves the previous entry (or nothing) in place.
 * The file name is the SHA-256 of the recording URI, so an arbitrarily long
 * locator never reaches a path limit, and the identity — not the name — decides
 * whether the entry may be used.
 */
class FileWaveformEnvelopeStore(
    private val root: File,
    private val maxTotalBytes: Long = DEFAULT_WAVEFORM_STORE_BYTES,
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * Ticket 23 test seam: writes the encoded entry to the temp file. The
     * production writer syncs before returning; a test writer can stop halfway
     * to model an interrupted write.
     */
    private val writeBytes: (File, ByteArray) -> Unit = ::writeWaveformEntryFile,
) : WaveformEnvelopeStore {

    override suspend fun read(identity: RecordingIdentity): WaveformEnvelope? =
        withContext(Dispatchers.IO) {
            val file = fileFor(identity.uri)
            if (!file.isFile) return@withContext null
            val envelope = runCatching {
                decodeWaveformEntry(file.readBytes(), identity)
            }.getOrNull()
            if (envelope == null) {
                // Only complete, current entries are kept: a truncated, corrupt,
                // re-versioned or foreign file is discarded so the next open
                // rebuilds it instead of failing on it forever.
                file.delete()
                return@withContext null
            }
            // Last access, not last write: eviction is least-recently-used so a
            // song the learner keeps returning to survives a cold session.
            file.setLastModified(clock())
            envelope
        }

    override suspend fun write(
        identity: RecordingIdentity,
        envelope: WaveformEnvelope,
    ): Boolean = withContext(Dispatchers.IO) {
        if (envelope.peaks.isEmpty() || envelope.intervalMs <= 0) return@withContext false
        val bytes = runCatching { encodeWaveformEntry(identity, envelope) }.getOrNull()
            ?: return@withContext false
        if (bytes.size.toLong() > maxTotalBytes) return@withContext false
        val target = fileFor(identity.uri)
        val temp = File(root, target.name + WAVEFORM_STORE_TEMP_SUFFIX)
        try {
            root.mkdirs()
            // A leftover temp file from an interrupted write is replaced, never
            // read: the temp name is only ever an output.
            writeBytes(temp, bytes)
            if (temp.length() != bytes.size.toLong()) {
                temp.delete()
                return@withContext false
            }
            publish(temp, target)
            target.setLastModified(clock())
        } catch (_: Exception) {
            temp.delete()
            return@withContext false
        }
        enforceBound()
        true
    }

    override suspend fun delete(uri: String): Unit = withContext(Dispatchers.IO) {
        val target = fileFor(uri)
        target.delete()
        File(root, target.name + WAVEFORM_STORE_TEMP_SUFFIX).delete()
        Unit
    }

    /**
     * Ticket 23 test/observability seam: the one file a recording's envelope
     * lives in, hashed so long URIs stay inside path limits.
     */
    internal fun fileFor(uri: String): File = File(root, "${hashOf(uri)}$WAVEFORM_STORE_FILE_SUFFIX")

    /** Ticket 23: the store never exceeds [maxTotalBytes]; least recent goes first. */
    private fun enforceBound() {
        val entries = root.listFiles { file ->
            file.isFile &&
                (file.name.endsWith(WAVEFORM_STORE_FILE_SUFFIX) ||
                    file.name.endsWith(WAVEFORM_STORE_TEMP_SUFFIX))
        }?.toMutableList() ?: return
        var total = entries.sumOf { it.length() }
        if (total <= maxTotalBytes) return
        entries.sortWith(compareBy<File>({ it.lastModified() }, { it.name }))
        for (entry in entries) {
            if (total <= maxTotalBytes) break
            val bytes = entry.length()
            if (entry.delete()) total -= bytes
        }
    }

    private fun hashOf(key: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val value = byte.toInt() and 0xFF
            hex.append(HEX_DIGITS[value ushr 4]).append(HEX_DIGITS[value and 0x0F])
        }
        return hex.toString()
    }

    private fun publish(temp: File, target: File) {
        try {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private companion object {
        const val HEX_DIGITS = "0123456789abcdef"
    }
}

/** Ticket 23: the production temp writer: write everything, sync, then return. */
internal fun writeWaveformEntryFile(file: File, bytes: ByteArray) {
    FileOutputStream(file).use { out ->
        out.write(bytes)
        out.flush()
        // The rename is only atomic if the bytes are already durable.
        out.fd.sync()
    }
}

/** Ticket 23: unsigned 16-bit peak scale (0..65535). */
private const val PEAK_SCALE = 65_535f

/** Ticket 23: the header's duration may exceed the covered audio by the metadata fallback. */
private const val MAX_DURATION_SLACK_MS = 1_000L

/** Ticket 23: a locator longer than this cannot be a recording we stored. */
private const val MAX_URI_BYTES = 4_096

private const val ENTRY_MAGIC = 0x4C415756 // "LAWV"

/**
 * Ticket 23: encodes one versioned entry — header, identity, checksum and the
 * peaks as unsigned 16-bit values. A peak keeps ~1.5e-5 of amplitude, which is
 * far below one drawn column.
 */
internal fun encodeWaveformEntry(
    identity: RecordingIdentity,
    envelope: WaveformEnvelope,
): ByteArray {
    val uriBytes = identity.uri.toByteArray(Charsets.UTF_8)
    require(uriBytes.size <= MAX_URI_BYTES) { "recording locator too long" }
    val payload = ByteArray(envelope.intervalCount * 2)
    var offset = 0
    for (peak in envelope.peaks) {
        val value = (peak.coerceIn(0f, 1f) * PEAK_SCALE + 0.5f).toInt()
        payload[offset++] = (value shr 8).toByte()
        payload[offset++] = value.toByte()
    }
    val bytes = ByteArrayOutputStream(payload.size + HEADER_RESERVE_BYTES + uriBytes.size)
    DataOutputStream(bytes).use { out ->
        out.writeInt(ENTRY_MAGIC)
        out.writeInt(WAVEFORM_STORE_FORMAT_VERSION)
        out.writeInt(envelope.intervalMs)
        out.writeLong(envelope.durationMs)
        out.writeInt(envelope.intervalCount)
        out.writeInt(uriBytes.size)
        out.write(uriBytes)
        out.writeInt(identity.revision)
        writeNullableLong(out, identity.sizeBytes)
        writeNullableLong(out, identity.lastModifiedMs)
        out.writeInt(payload.size)
        out.writeInt(crcOf(payload))
        out.write(payload)
    }
    return bytes.toByteArray()
}

/**
 * Ticket 23: decodes an entry, or null when anything about it is wrong — magic,
 * format version, interval width, count, duration, length, checksum or the
 * identity it was written for. The caller never sees a partially valid entry.
 */
internal fun decodeWaveformEntry(
    bytes: ByteArray,
    identity: RecordingIdentity,
): WaveformEnvelope? = try {
    parseWaveformEntry(bytes, identity)
} catch (_: Exception) {
    null
}

private fun parseWaveformEntry(
    bytes: ByteArray,
    identity: RecordingIdentity,
): WaveformEnvelope {
    val input = DataInputStream(ByteArrayInputStream(bytes))
    require(input.readInt() == ENTRY_MAGIC) { "not a waveform entry" }
    require(input.readInt() == WAVEFORM_STORE_FORMAT_VERSION) { "incompatible format version" }
    val intervalMs = input.readInt()
    require(intervalMs == WAVEFORM_INTERVAL_MS) { "wrong interval width" }
    val durationMs = input.readLong()
    val intervalCount = input.readInt()
    require(intervalCount in 1..WAVEFORM_MAX_INTERVALS) { "impossible interval count" }
    val uriLength = input.readInt()
    require(uriLength in 0..MAX_URI_BYTES) { "impossible locator length" }
    val uriBytes = ByteArray(uriLength).also { input.readFully(it) }
    val revision = input.readInt()
    val sizeBytes = readNullableLong(input)
    val lastModifiedMs = readNullableLong(input)
    val payloadLength = input.readInt()
    val checksum = input.readInt()
    require(payloadLength == intervalCount * 2) { "payload does not match the interval count" }
    val coveredMs = intervalCount.toLong() * intervalMs
    require(durationMs >= coveredMs && durationMs <= coveredMs + MAX_DURATION_SLACK_MS) {
        "duration does not match the intervals"
    }
    // Identity is exact, including the size/modified snapshot from ticket 22: a
    // relink, a replacement or a metadata change rebuilds instead of reusing.
    val stored = RecordingIdentity(
        uri = String(uriBytes, Charsets.UTF_8),
        revision = revision,
        sizeBytes = sizeBytes,
        lastModifiedMs = lastModifiedMs,
    )
    require(stored == identity) { "entry belongs to another recording revision" }
    val payload = ByteArray(payloadLength)
    input.readFully(payload)
    require(input.available() == 0) { "trailing bytes after the payload" }
    require(crcOf(payload) == checksum) { "checksum mismatch" }
    val peaks = FloatArray(intervalCount) { interval ->
        val high = payload[interval * 2].toInt() and 0xFF
        val low = payload[interval * 2 + 1].toInt() and 0xFF
        ((high shl 8) or low) / PEAK_SCALE
    }
    return WaveformEnvelope(peaks = peaks, intervalMs = intervalMs, durationMs = durationMs)
}

private fun writeNullableLong(out: DataOutputStream, value: Long?) {
    out.writeBoolean(value != null)
    if (value != null) out.writeLong(value)
}

private fun readNullableLong(input: DataInputStream): Long? =
    if (input.readBoolean()) input.readLong() else null

private fun crcOf(payload: ByteArray): Int = CRC32().apply { update(payload) }.value.toInt()

/** Ticket 23: magic + version + interval + duration + count + lengths. */
private const val HEADER_RESERVE_BYTES = 4 + 4 + 4 + 8 + 4 + 4 + 4 + 1 + 8 + 1 + 8 + 4 + 4
