package com.lyricautopsy.app.usercontent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The parser is recursive descent, so it needs limits of its own: a huge file
 * must be a rejected import instead of a memory spike, and a deeply nested one a
 * `JsonException` instead of a `StackOverflowError`.
 */
class UserContentJsonTest {
    @Test
    fun `an array nested past the depth limit is rejected`() {
        val tooDeep = "[".repeat(MAX_JSON_DEPTH + 1) + "]".repeat(MAX_JSON_DEPTH + 1)

        val message = rejectionMessage(tooDeep)

        assertTrue("real message: $message", message.contains("嵌套过深"))
    }

    @Test
    fun `an object nested past the depth limit is rejected`() {
        val tooDeep = buildString {
            repeat(MAX_JSON_DEPTH + 1) { append("{\"a\":") }
            append("null")
            repeat(MAX_JSON_DEPTH + 1) { append('}') }
        }

        val message = rejectionMessage(tooDeep)

        assertTrue("real message: $message", message.contains("嵌套过深"))
    }

    @Test
    fun `nesting exactly at the depth limit is still accepted`() {
        val atLimit = "[".repeat(MAX_JSON_DEPTH) + "]".repeat(MAX_JSON_DEPTH)

        // No exception: the limit rejects *more* than MAX_JSON_DEPTH, not that much.
        Json.parse(atLimit)
    }

    @Test
    fun `a document larger than the character limit is rejected before parsing`() {
        // Not valid JSON past the prefix either; the size check must fire first.
        val huge = "{\"format\":\"" + "x".repeat(MAX_JSON_CHARS) + "\"}"

        val message = rejectionMessage(huge)

        assertTrue("real message: $message", message.contains("文件过大"))
    }

    @Test
    fun `an ordinary document is still parsed`() {
        val parsed = Json.parse(
            """{"format":"lyricautopsy-user-content","version":1,
               "lexemes":[{"externalUuid":"u","tags":["chorus"]}]}""",
        )

        val root = parsed as JsonValue.Obj
        assertEquals(USER_CONTENT_EXPORT_FORMAT, root.stringOrNull("format"))
        assertEquals(1L, root.longOrNull("version"))
        assertEquals(1, root.arrayOrNull("lexemes")!!.size)
    }

    @Test
    fun `a decoded file reports the depth limit as a rejection`() {
        val tooDeep = "[".repeat(MAX_JSON_DEPTH + 1) + "]".repeat(MAX_JSON_DEPTH + 1)

        val result = decodeUserContent(tooDeep)

        assertTrue(result is UserContentDecode.Rejected)
        assertTrue((result as UserContentDecode.Rejected).reason.contains("嵌套过深"))
    }

    @Test
    fun `a decimal or exponent literal is rejected instead of silently truncated`() {
        // `toDouble().toLong()` used to turn these into 1 and 1000; a document
        // whose number was not what was written must never look valid.
        listOf("{\"a\":1.5}", "{\"a\":1e3}", "{\"a\":-2.0E-3}").forEach { document ->
            val message = rejectionMessage(document)
            assertTrue("real message for $document: $message", message.contains("不支持小数或指数"))
        }

        // Plain integers, negative included, are still accepted unchanged.
        val root = Json.parse("{\"a\":-7,\"b\":42}") as JsonValue.Obj
        assertEquals(-7L, root.longOrNull("a"))
        assertEquals(42L, root.longOrNull("b"))
    }

    private fun rejectionMessage(text: String): String = try {
        Json.parse(text)
        fail("expected the parser to reject the document")
        ""
    } catch (exception: JsonException) {
        exception.message.orEmpty()
    }
}
