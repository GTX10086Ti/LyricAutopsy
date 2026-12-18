package com.lyricautopsy.app.library

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioContentDigestTest {
    @Test
    fun `digest compares bytes independent of provider and filename`() {
        val bytes = ByteArray(100_000) { (it % 251).toByte() }
        val first = digestAudio { ByteArrayInputStream(bytes) }
        val second = digestAudio { ByteArrayInputStream(bytes.copyOf()) }

        assertEquals(100_000L, first.byteSize)
        assertEquals("cd2df694e424bc7968cc37f47751019e5ca0cd1bdf2e479ea537c3a1c32ee1aa", first.sha256)
        assertEquals(first, second)
    }

    @Test
    fun `empty stream has known digest`() {
        assertEquals(
            AudioContentDigest(0L, "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
            digestAudio { ByteArrayInputStream(byteArrayOf()) },
        )
    }
}
