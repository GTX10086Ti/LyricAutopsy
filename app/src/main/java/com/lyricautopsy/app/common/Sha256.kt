package com.lyricautopsy.app.common

import java.security.MessageDigest

/**
 * The one SHA-256 → lowercase-hex conversion in the app.
 *
 * Two fingerprints (the import draft and the Grammar Pack request) must agree
 * with the platform's SHA-256 byte for byte, so the hex loop exists once: a
 * second copy is a second chance to change the case or the nibble order and
 * silently invalidate files written by an older build.
 */
object Sha256 {
    private const val HEX = "0123456789abcdef"

    /** Lowercase hex of [bytes]. */
    fun hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val builder = StringBuilder(digest.size * 2)
        digest.forEach { byte ->
            val value = byte.toInt() and 0xFF
            builder.append(HEX[value ushr 4])
            builder.append(HEX[value and 0x0F])
        }
        return builder.toString()
    }

    /** Lowercase hex of [text] encoded as UTF-8. */
    fun hexOf(text: String): String = hex(text.toByteArray(Charsets.UTF_8))
}
