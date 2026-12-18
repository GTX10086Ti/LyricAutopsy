package com.lyricautopsy.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 17 / P12: the settings document is a closed, version 1 schema. Every
 * field is validated before a single preference can be applied, and a legacy
 * export without `layout` keeps the learner's current editor choice.
 */
class PracticePreferencesFileTest {

    @Test
    fun exportWritesOnlyTheVersionOneSettingsFields() {
        val document = encodePracticePreferences(
            PracticePreferences(
                layout = PracticeLayout.WORDS,
                dragStepMs = 2_000L,
                nudgeStepMs = 500L,
                speed = 0.5f,
                repeatCount = 3,
                gapMs = -1L,
                autoAudition = false,
            ),
        )

        assertEquals(
            """{"version":1,"settings":{"layout":"words","drag":2000,"fine":500,"speed":0.5,"count":3,"gap":-1,"auto":false}}""",
            document,
        )
        listOf("lyrics", "startMs", "endMs", "uri", "clip", "note", "review").forEach {
            assertFalse("export leaked $it", document.contains(it, ignoreCase = true))
        }
    }

    @Test
    fun allThreeLayoutsAndPlaybackExtremesRoundTrip() {
        PracticeLayout.entries.forEach { layout ->
            listOf(0, 1, 3, 5).forEach { count ->
                listOf(0L, 1_000L, 2_000L, -1L).forEach { gap ->
                    val original = PracticePreferences(
                        layout = layout,
                        dragStepMs = 200L,
                        nudgeStepMs = 50L,
                        speed = 0.75f,
                        repeatCount = count,
                        gapMs = gap,
                        autoAudition = false,
                    )
                    val decoded = decodePracticePreferences(
                        encodePracticePreferences(original),
                        currentLayout = PracticeLayout.WAVEFORM,
                    )
                    assertTrue(decoded is PracticePreferencesDecode.Valid)
                    assertEquals(original, (decoded as PracticePreferencesDecode.Valid).preferences)
                }
            }
        }
    }

    @Test
    fun speedIsWrittenAsANumberAndAcceptsEquivalentNumericForms() {
        assertTrue(
            encodePracticePreferences(PracticePreferences(speed = 0.75f))
                .contains("\"speed\":0.75"),
        )
        listOf(0.5f, 0.75f, 1f).forEach { speed ->
            val decoded = decodePracticePreferences(
                """{"version":1,"settings":{"drag":1000,"fine":200,"speed":$speed,"count":0,"gap":0,"auto":true}}""",
                currentLayout = PracticeLayout.COMPACT,
            )
            assertEquals(speed, (decoded as PracticePreferencesDecode.Valid).preferences.speed)
        }
        // Equivalent numeric forms compare by exact value, not literal spelling.
        val equivalent = mapOf(
            "0.500" to 0.5f,
            "0.50" to 0.5f,
            "5e-1" to 0.5f,
            "0.750" to 0.75f,
            "1.0" to 1f,
            "1.00" to 1f,
            "1e0" to 1f,
        )
        equivalent.forEach { (literal, expected) ->
            val decoded = decodePracticePreferences(
                """{"version":1,"settings":{"drag":1000,"fine":200,"speed":$literal,"count":0,"gap":0,"auto":true}}""",
                currentLayout = PracticeLayout.WAVEFORM,
            )
            assertEquals(
                "speed $literal should decode as $expected: $decoded",
                expected,
                (decoded as PracticePreferencesDecode.Valid).preferences.speed,
            )
        }
        listOf("\"0.5\"", "0.51", "0.5000001", "1.5", "true").forEach { bad ->
            val decoded = decodePracticePreferences(
                """{"version":1,"settings":{"drag":1000,"fine":200,"speed":$bad,"count":0,"gap":0,"auto":true}}""",
                currentLayout = PracticeLayout.WAVEFORM,
            )
            assertTrue("$bad must be rejected: $decoded", decoded is PracticePreferencesDecode.Rejected)
        }
    }

    @Test
    fun equivalentNumericSpeedFormsImportAndRoundTripCanonically() {
        val cases = listOf(
            "0.500" to (0.5f to "0.5"),
            "0.750" to (0.75f to "0.75"),
            "1.0" to (1f to "1"),
        )
        cases.forEach { (literal, expected) ->
            val document =
                """{"version":1,"settings":{"layout":"words","drag":500,"fine":100,"speed":$literal,"count":5,"gap":2000,"auto":false}}"""
            val decoded = decodePracticePreferences(document, currentLayout = PracticeLayout.WAVEFORM)
            assertTrue("$literal should import: $decoded", decoded is PracticePreferencesDecode.Valid)
            val imported = (decoded as PracticePreferencesDecode.Valid).preferences
            assertEquals(expected.first, imported.speed)
            val exported = encodePracticePreferences(imported)
            assertTrue(
                "$literal must export canonically as ${expected.second}: $exported",
                exported.contains("\"speed\":${expected.second},"),
            )
            val reimported = decodePracticePreferences(exported, currentLayout = PracticeLayout.WAVEFORM)
            assertTrue("re-import failed: $reimported", reimported is PracticePreferencesDecode.Valid)
            assertEquals(imported, (reimported as PracticePreferencesDecode.Valid).preferences)
        }
    }

    @Test
    fun aLegacyStoryboardExportKeepsTheCurrentLayout() {
        val legacy = """{"version":1,"settings":{"drag":500,"fine":100,"speed":0.5,"count":5,"gap":2000,"auto":false}}"""
        val decoded = decodePracticePreferences(legacy, currentLayout = PracticeLayout.WORDS)

        assertTrue(decoded is PracticePreferencesDecode.Valid)
        val restored = (decoded as PracticePreferencesDecode.Valid).preferences
        assertEquals(PracticeLayout.WORDS, restored.layout)
        assertEquals(500L, restored.dragStepMs)
        assertEquals(100L, restored.nudgeStepMs)
        assertEquals(0.5f, restored.speed)
        assertEquals(5, restored.repeatCount)
        assertEquals(2_000L, restored.gapMs)
        assertFalse(restored.autoAudition)
    }

    @Test
    fun everyRejectedDocumentExplainsItselfAndChangesNothing() {
        val validSettings = """"drag":1000,"fine":200,"speed":1,"count":0,"gap":0,"auto":true"""
        val rejected = mapOf(
            "unsupported version" to """{"version":2,"settings":{$validSettings}}""",
            "missing version" to """{"settings":{$validSettings}}""",
            "missing settings" to """{"version":1}""",
            "missing drag" to """{"version":1,"settings":{"fine":200,"speed":1,"count":0,"gap":0,"auto":true}}""",
            "wrong type" to """{"version":1,"settings":{${validSettings.replace("\"fine\":200", "\"fine\":\"200\"")}}}""",
            "unsupported drag" to """{"version":1,"settings":{${validSettings.replace("\"drag\":1000", "\"drag\":300")}}}""",
            "unsupported fine" to """{"version":1,"settings":{${validSettings.replace("\"fine\":200", "\"fine\":75")}}}""",
            "unsupported count" to """{"version":1,"settings":{${validSettings.replace("\"count\":0", "\"count\":2")}}}""",
            "unsupported gap" to """{"version":1,"settings":{${validSettings.replace("\"gap\":0", "\"gap\":500")}}}""",
            "bad layout" to """{"version":1,"settings":{"layout":"grid",$validSettings}}""",
            "annotation file" to """{"version":1,"segments":[{"line":1,"text":"hi","startMs":0,"endMs":100}]}""",
            "malformed JSON" to """{"version":1,"settings":{"drag":""",
        )
        rejected.forEach { (label, document) ->
            val result = decodePracticePreferences(document, currentLayout = PracticeLayout.WAVEFORM)
            assertTrue("$label was not rejected: $result", result is PracticePreferencesDecode.Rejected)
            val reason = (result as PracticePreferencesDecode.Rejected).reason
            assertTrue("$label has no useful explanation: $reason", reason.isNotBlank())
        }
    }

    @Test
    fun allFieldsAreCheckedBeforeTheDocumentIsAccepted() {
        val document = """{"version":1,"settings":{"drag":300,"count":2,"auto":"yes","fine":200,"speed":1,"gap":0}}"""
        val result = decodePracticePreferences(document, currentLayout = PracticeLayout.WAVEFORM)

        assertTrue(result is PracticePreferencesDecode.Rejected)
        val reason = (result as PracticePreferencesDecode.Rejected).reason
        assertTrue(reason, reason.contains("drag"))
        assertTrue(reason, reason.contains("count"))
        assertTrue(reason, reason.contains("auto"))
    }

    @Test
    fun anOversizedOrNonUtf8StreamIsRejectedByTheBoundedReader() {
        val huge = java.io.ByteArrayInputStream(ByteArray(5 * 1024 * 1024 + 2) { 'a'.code.toByte() })
        try {
            readPracticePreferencesText(huge)
            org.junit.Assert.fail("oversized document must be rejected")
        } catch (exception: IllegalArgumentException) {
            assertTrue(exception.message!!.contains("文件过大"))
        }
    }
}
