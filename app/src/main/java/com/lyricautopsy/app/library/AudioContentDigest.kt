package com.lyricautopsy.app.library

import java.io.InputStream
import java.security.MessageDigest

/** Stable evidence for comparing recordings selected through different providers. */
data class AudioContentDigest(val byteSize: Long, val sha256: String)

/** Reads a provider stream once with bounded memory; callers must invoke outside Room. */
fun digestAudio(openStream: () -> InputStream): AudioContentDigest {
    val digest = MessageDigest.getInstance("SHA-256")
    var size = 0L
    openStream().use { input ->
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) continue
            size += count
            digest.update(buffer, 0, count)
        }
    }
    return AudioContentDigest(size, digest.digest().joinToString("") { "%02x".format(it) })
}
