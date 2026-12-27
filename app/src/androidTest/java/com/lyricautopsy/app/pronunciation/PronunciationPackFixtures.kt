package com.lyricautopsy.app.pronunciation

import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.sin

/** Ticket 12: real decodable audio fixtures generated on device (no host files). */
internal object PronunciationPackFixtures {
    /** A real mono MP3 (22050 Hz, 32 kbps, 0.2 s tone) with a Xing header. */
    private const val MP3_BASE64 =
        "SUQzBAAAAAAAIlRTU0UAAAAOAAADTGF2ZjYzLjUuMTAxAAAAAAAAAAAAAAD/83DAAAAAAAAAAAAASW5mbwAAAA8AAAAKAAAEywA7Ozs7Ozs7OztRUVFRUVFRUVFRZ2dnZ2dnZ2dnZ319fX19fX19fX2SkpKSkpKSkpKSqKioqKioqKioqL6+vr6+vr6+vr7U1NTU1NTU1NTU6urq6urq6urq6v////////////8AAAAATGF2YzYzLjcuAAAAAAAAAAAAAAAAAvMGAAAAAAAABMvoZLXsAAAAAAAAAAAAAAAAAP/zQMQAFGiGcBdYGAB/5KAmOmOmOkOkWpvA7oKkLZmE5tic6nWZtSChqbuO7kYhh/H8jEYpLDuBgYGLB94gBAEMuH+jdy/hjgN/DHL+4MRACYP5MEHYDP935cPggGNKbERQwgYDAgEA//NCxAkWyXKdn5poAgAAGBJhaT9yXiWSEUWGDSEGzAS0C0xbImtSABPoyJ6JiJb+FuBagVr8kR6j1Mv8cwwxNHqPX/zIvF4xLpdS//y8SRiXS6ZF4vHf8qEgaEoSBorVEbcJTuzGhd2G//NAxAkUcFowfd4AAFDoYDoEhgSiMGC6GkYbYJRhPjTGTSQUe96j5lBDykQxhgHgEGBWBoGARgIAVFZw215VXjbFN1PRfJf+pv9du3/1fp1f9X//9KESS+/96utGMBUCey+qmQKAAjD/80LEEhSA+hhK/sRkCwAfN5cJrgOIiw8qF5pNPnRUamn+bZ7P9On8b6NAuod28qOYsm9XUVWhsva+KEKTjzAoqfIOdYiiWcv4t2vcHYAAFrpTTbZBXQGYPLRKUw6kUcEZcY8BE8s9eNP/80DEHA0IQkJeFvwgKRZPqI3/ro81qrv//Z+zj/X2bPY/u//3qjdd+t6qtiMXohRtWGLjGARAEZtHxUsA8osSX681FbzZvVWXsooUpqdXpV8n/wJv6um6z+rGna2bJzEFf9+U0YAAFf/zQsRCD7hOHCrv9ECttNxyMV0CJjOQ+0ZckssdMqS4sB00GRWTQrtFF9+/18j/3r/ZUhud+j1fksXu/q2+rp/oG3+cu23GfakofxeYEBRGQLTBPA7MGoJwwpAFDUKH2MKkDcwHgMDAWP/zQMRfDcBCOl4u/CABgUAYvORXZHSGFUegzde37//Jf9//+3+rFPej+3/xZQTTQ2Ig2cABtDwwQCjBwgCwBLIhwRMkyiKmnWaYICZhglmyAUgPOBCABCAyMH1QvgfmFwYnMrCtRQPA//NCxIMR4FZMf14QABwDEgpQdQoIUF4j83TNSGi5RcpNfIuVyADmEQFBCFiGkFID/Fli5yJiyBzCIDNpJJUkl/8vm5OIM6qZdLpkXiaMS6XTL/+mmXC4gXy+mXEATB4KgHBoS//6Z0sq//NAxJclihp0XZyQAAVHNeDoGwEhGVatWxHIIgdLMBk+OINUZJBqTXWlx4RA1nuCslLHiz4Kw1U8t/8Re7ph3//iXljynxL///1nakxBTUUzLjEwMSAoYmV0YSAzKaqqqqqqqqqqqqr/80LEWw+QZhgfzBgAqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqo="

    fun mp3Bytes(): ByteArray = Base64.getDecoder().decode(MP3_BASE64)

    fun wavBytes(
        durationMs: Int = 200,
        sampleRate: Int = 16_000,
        frequency: Double = 440.0,
    ): ByteArray {
        val frameCount = (sampleRate.toLong() * durationMs / 1000L).toInt().coerceAtLeast(1)
        val pcm = ByteArray(frameCount * 2)
        for (frame in 0 until frameCount) {
            val value = (sin(2.0 * PI * frequency * frame / sampleRate) * 8_000.0).toInt().toShort()
            pcm[frame * 2] = (value.toInt() and 0xFF).toByte()
            pcm[frame * 2 + 1] = ((value.toInt() shr 8) and 0xFF).toByte()
        }
        val dataBytes = pcm.size
        val buffer = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        buffer.putInt(36 + dataBytes)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16)
        buffer.putShort(1)
        buffer.putShort(1)
        buffer.putInt(sampleRate)
        buffer.putInt(sampleRate * 2)
        buffer.putShort(2)
        buffer.putShort(16)
        buffer.put("data".toByteArray(Charsets.US_ASCII))
        buffer.putInt(dataBytes)
        buffer.put(pcm)
        return buffer.array()
    }

    fun manifestJson(
        packageId: String,
        version: String = "1.0.0",
        name: String,
        language: String,
        type: String = "pronunciation",
        author: String? = "LyricAutopsy",
        formatVersion: Int = 1,
    ): String = buildString {
        append("{")
        append("\"formatVersion\":").append(formatVersion).append(",")
        append("\"packageId\":\"").append(packageId).append("\",")
        append("\"version\":\"").append(version).append("\",")
        append("\"name\":\"").append(name).append("\",")
        append("\"language\":\"").append(language).append("\",")
        append("\"type\":\"").append(type).append("\"")
        if (author != null) append(",\"author\":\"").append(author).append("\"")
        append("}")
    }

    fun tableCsv(
        vararg rows: String,
        header: String = "recording_id,headword,reading,label,audio",
    ): String = (listOf(header) + rows).joinToString("\n")

    fun zip(
        file: File,
        manifest: String,
        table: String,
        audio: Map<String, ByteArray>,
        extraEntries: Map<String, ByteArray> = emptyMap(),
    ): File {
        file.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("pronunciation.csv"))
            zip.write(table.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            audio.forEach { (path, bytes) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
            extraEntries.forEach { (path, bytes) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    fun rawZip(file: File, entries: List<Pair<String, ByteArray>>): File {
        file.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            entries.forEach { (path, bytes) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHexLower()

    fun sha256(file: File): String = sha256(file.readBytes())

    fun directoryHashes(root: File): Map<String, String> {
        if (!root.exists()) return emptyMap()
        return root.walkTopDown()
            .filter { it.isFile }
            .associate { file ->
                file.relativeTo(root).invariantSeparatorsPath to sha256(file)
            }
    }
}
