package com.lyricautopsy.app.trackbundle

import java.security.MessageDigest

/**
 * Deterministic content fingerprint for an import draft. It is based on the
 * selected media URI and raw LRC lines so the same selection always yields the
 * same stable draft identity. Duplicate detection checks the external UUID
 * first, then this fingerprint; because the URI is part of the payload, media
 * information participates in deduplication without relying on title alone.
 */
object TrackBundleFingerprint {
    private const val VERSION = "track-bundle-v1"
    private val HEX = "0123456789abcdef".toCharArray()

    fun calculate(uriString: String, rawLyricLines: List<String>): String {
        val payload = StringBuilder()
        appendPart(payload, "version", VERSION)
        appendPart(payload, "uri", uriString)
        rawLyricLines.forEachIndexed { index, line ->
            appendPart(payload, "line:$index", line)
        }

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(payload.toString().toByteArray(Charsets.UTF_8))
        val result = StringBuilder(digest.size * 2)
        digest.forEach { byte ->
            val value = byte.toInt() and 0xff
            result.append(HEX[value shr 4]).append(HEX[value and 0x0f])
        }
        return result.toString()
    }

    private fun appendPart(builder: StringBuilder, key: String, value: String) {
        builder.append(key.length).append(':').append(key)
            .append(value.length).append(':').append(value)
            .append('\u0000')
    }
}
