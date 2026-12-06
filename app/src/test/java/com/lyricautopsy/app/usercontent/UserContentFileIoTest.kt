package com.lyricautopsy.app.usercontent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/**
 * The import cap is enforced while reading, not from `available()`: a stream that
 * lies about its size (or has none) must still be refused once it passes the cap,
 * and nothing past the cap may be read into memory.
 */
class UserContentFileIoTest {
    @Test
    fun `text under the cap is read as utf 8`() {
        val bytes = "{\"note\":\"连读\"}".toByteArray(Charsets.UTF_8)

        val read = readUserContentText(ByteArrayInputStream(bytes))

        assertEquals(UserContentFileRead.Read("{\"note\":\"连读\"}"), read)
    }

    @Test
    fun `a file exactly at the cap is accepted`() {
        val bytes = ByteArray(MAX_USER_CONTENT_BYTES) { 'a'.code.toByte() }

        val read = readUserContentText(ByteArrayInputStream(bytes))

        assertTrue(read is UserContentFileRead.Read)
        assertEquals(MAX_USER_CONTENT_BYTES, (read as UserContentFileRead.Read).text.length)
    }

    @Test
    fun `a file one byte past the cap is refused`() {
        val bytes = ByteArray(MAX_USER_CONTENT_BYTES + 1) { 'a'.code.toByte() }

        val read = readUserContentText(ByteArrayInputStream(bytes))

        assertEquals(UserContentFileRead.TooLarge(MAX_USER_CONTENT_BYTES), read)
    }

    @Test
    fun `reading stops as soon as the cap is passed`() {
        // A stream that would keep producing data: the reader must not drain it.
        val endless = object : InputStream() {
            var produced = 0
            override fun read(): Int {
                produced++
                return 'a'.code
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                produced += length
                buffer.fill('a'.code.toByte(), offset, offset + length)
                return length
            }
        }

        val read = readUserContentText(endless, maxBytes = 1024)

        assertEquals(UserContentFileRead.TooLarge(1024), read)
        // One chunk past the limit at most; a full drain would be unbounded.
        assertTrue("produced too much: ${endless.produced}", endless.produced <= 1024 + 8 * 1024)
    }

    @Test
    fun `an empty file reads as empty text`() {
        assertEquals(
            UserContentFileRead.Read(""),
            readUserContentText(ByteArrayInputStream(ByteArray(0))),
        )
    }

    @Test
    fun `a broken stream surfaces as failure instead of a half read`() {
        val broken = object : InputStream() {
            override fun read(): Int = throw IOException("broken pipe")
        }

        try {
            readUserContentText(broken)
            org.junit.Assert.fail("expected the read failure to propagate")
        } catch (expected: IOException) {
            assertEquals("broken pipe", expected.message)
        }
    }
}
