package com.lyricautopsy.app.migration

import java.security.MessageDigest

/**
 * SHA-256 checksums over the *exact* text of each section.
 *
 * Hashing the encoded section string (not a re-serialised object graph) means a
 * single changed character anywhere in a section is detected, and the mismatch
 * is attributed to the named section rather than to the package as a whole.
 */
object MigrationChecksums {
    private const val HEX = "0123456789abcdef"
    private val HEX64 = Regex("^[0-9a-f]{64}$")

    /** Lowercase SHA-256 hex of UTF-8 [text]. */
    fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val builder = StringBuilder(digest.size * 2)
        digest.forEach { byte ->
            val value = byte.toInt() and 0xFF
            builder.append(HEX[value ushr 4])
            builder.append(HEX[value and 0x0F])
        }
        return builder.toString()
    }

    /** Digest for every section, in stable key order. */
    fun compute(sections: Map<String, String>): Map<String, String> =
        sections.entries
            .sortedBy { it.key }
            .associate { it.key to sha256(it.value) }

    /**
     * Names of sections whose current text does not match [expected].
     *
     * A missing or malformed expected digest is also a mismatch of that section,
     * so the caller can name it instead of returning a generic error.
     */
    fun verify(sections: Map<String, String>, expected: Map<String, String>): List<String> =
        sections.keys.sorted().filter { section ->
            val digest = expected[section]
            digest == null || !isValidHex(digest) || sha256(sections.getValue(section)) != digest
        }

    /** Whether [value] is a canonical 64-character lowercase SHA-256 hex string. */
    fun isValidHex(value: String): Boolean = HEX64.matches(value)
}
