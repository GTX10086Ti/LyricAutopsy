package com.lyricautopsy.app.migration

import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MigrationPendingPronunciationsTest {
    private val row = PortablePendingPronunciation(
        requestUuid = "req-1",
        language = "ja",
        selectedText = "  残って\n「quote」 \" \\ \uD83C\uDFA4\r\n尾  ",
        lexemeExternalUuid = "lex-uuid-1",
        trackExternalUuid = "deleted-song-uuid",
        versionUuid = "version-uuid-1",
        lineKey = "line-key-1",
        contextText = "原句 snapshot 保留\n第二行",
        createdAt = 1_700_000_000_123L,
    )

    @Test
    fun codecRoundTripsExactTextAndNullableFields() {
        val second = row.copy(
            requestUuid = "req-2",
            language = "en",
            selectedText = "hello, \"world\"\nnext",
            lexemeExternalUuid = null,
            trackExternalUuid = null,
            versionUuid = null,
            lineKey = null,
            contextText = null,
        )
        val encoded = MigrationPendingPronunciations.encodeSection(listOf(row, second))
        val decoded = MigrationPendingPronunciations.decodeSection(encoded)
        assertEquals(listOf(row, second), decoded)
        assertNull(decoded[1].trackExternalUuid)
        assertNull(decoded[1].lexemeExternalUuid)
        assertEquals(row.selectedText, decoded[0].selectedText)
    }

    @Test
    fun rejectsDuplicateRequestUuidAndBlankRequiredFieldsAndBadTypes() {
        assertNotNull(MigrationPendingPronunciations.rejectionReason(listOf(row, row)))
        assertNotNull(MigrationPendingPronunciations.rejectionReason(listOf(row.copy(requestUuid = " "))))
        assertNotNull(MigrationPendingPronunciations.rejectionReason(listOf(row.copy(language = ""))))
        assertNotNull(MigrationPendingPronunciations.rejectionReason(listOf(row.copy(language = "fr"))))
        assertNotNull(MigrationPendingPronunciations.rejectionReason(listOf(row.copy(selectedText = "   \n"))))
        assertNotNull(
            MigrationPendingPronunciations.rejectionReason(listOf(row.copy(lexemeExternalUuid = "  "))),
        )
        assertNull(MigrationPendingPronunciations.rejectionReason(listOf(row)))

        val badCreatedAt = Json.write(
            JsonValue.Arr(
                listOf(
                    JsonValue.Obj(
                        mapOf(
                            "requestUuid" to JsonValue.Str("r"),
                            "language" to JsonValue.Str("ja"),
                            "selectedText" to JsonValue.Str("x"),
                            "createdAt" to JsonValue.Bool(true),
                        ),
                    ),
                ),
            ),
        )
        assertFailsWithJson { MigrationPendingPronunciations.decodeSection(badCreatedAt) }

        val numericText = badCreatedAt.replace("\"x\"", "42")
        assertFailsWithJson { MigrationPendingPronunciations.decodeSection(numericText) }
        val numericTrack = Json.write(
            JsonValue.Arr(
                listOf(
                    JsonValue.Obj(
                        mapOf(
                            "requestUuid" to JsonValue.Str("r"),
                            "language" to JsonValue.Str("ja"),
                            "selectedText" to JsonValue.Str("x"),
                            "trackExternalUuid" to JsonValue.Num(123L),
                            "createdAt" to JsonValue.Num(1L),
                        ),
                    ),
                ),
            ),
        )
        assertFailsWithJson { MigrationPendingPronunciations.decodeSection(numericTrack) }
    }

    @Test
    fun missingSourceTrackOrMissingSuggestedLexemeIsNeverRejected() {
        val orphan = row.copy(
            trackExternalUuid = "no-local-track",
            lexemeExternalUuid = "no-local-lexeme",
        )
        assertNull(MigrationPendingPronunciations.rejectionReason(listOf(orphan)))
        val decoded = MigrationPendingPronunciations.decodeSection(
            MigrationPendingPronunciations.encodeSection(listOf(orphan)),
        )
        assertEquals(listOf(orphan), decoded)
    }

    private fun assertFailsWithJson(block: () -> Unit) {
        val error = runCatching { block() }.exceptionOrNull()
        assertTrue("expected JsonException, got $error", error is JsonException)
    }
}
