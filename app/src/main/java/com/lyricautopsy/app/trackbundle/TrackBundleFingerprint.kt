package com.lyricautopsy.app.trackbundle

import com.lyricautopsy.app.common.Sha256

/**
 * Deterministic content fingerprint for an import draft. It is based on the
 * selected media URI and raw LRC lines so the same selection always yields the
 * same stable draft identity. Duplicate detection checks the external UUID
 * first, then this fingerprint; because the URI is part of the payload, media
 * information participates in deduplication without relying on title alone.
 *
 * The hex encoding is shared with the Grammar Pack request ([Sha256]), so both
 * fingerprints stay byte-identical to the platform's SHA-256.
 */
object TrackBundleFingerprint {
    private const val VERSION = "track-bundle-v1"

    fun calculate(uriString: String, rawLyricLines: List<String>): String {
        val payload = StringBuilder()
        appendPart(payload, "version", VERSION)
        appendPart(payload, "uri", uriString)
        rawLyricLines.forEachIndexed { index, line ->
            appendPart(payload, "line:$index", line)
        }

        return Sha256.hex(payload.toString().toByteArray(Charsets.UTF_8))
    }

    private fun appendPart(builder: StringBuilder, key: String, value: String) {
        builder.append(key.length).append(':').append(key)
            .append(value.length).append(':').append(value)
            .append('\u0000')
    }
}
