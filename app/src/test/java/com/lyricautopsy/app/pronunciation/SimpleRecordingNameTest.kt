package com.lyricautopsy.app.pronunciation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 14: a simple ZIP's file names supply matching keys only. They never
 * supply an authoritative package or recording identity, and an unlabelled
 * reading stays unknown instead of being guessed from the name.
 */
class SimpleRecordingNameTest {
    private fun parsed(name: String): SimpleRecordingName.Parsed {
        val result = parseSimpleRecordingName(name)
        assertTrue("expected a parsed name for $name, got $result", result is SimpleRecordingName.Parsed)
        return result as SimpleRecordingName.Parsed
    }

    @Test
    fun parsesJapaneseVoicesIntoOneHeadwordAndReadingWithDistinctLabels() {
        val female = parsed("残る【のこる】@女声.mp3")
        assertEquals("残る", female.headword)
        assertEquals("のこる", female.readingKey)
        assertEquals("女声", female.label)

        val male = parsed("残る【のこる】@男声.mp3")
        assertEquals("残る", male.headword)
        assertEquals("のこる", male.readingKey)
        assertEquals("男声", male.label)

        assertNotEquals(female.label, male.label)
    }

    @Test
    fun parsesHeadwordOnlyWithoutARecordingByFilenameAlone() {
        val result = parsed("beautiful.mp3")
        assertEquals("beautiful", result.headword)
        assertNull(result.readingKey)
        assertEquals("", result.label)
    }

    @Test
    fun parsesOptionalReadingWithoutLabel() {
        val result = parsed("残る【のこる】.mp3")
        assertEquals("残る", result.headword)
        assertEquals("のこる", result.readingKey)
        assertEquals("", result.label)
    }

    @Test
    fun parsesEnglishNameWithLabelAndKeepsItSeparateFromSpelling() {
        val plain = parsed("beautiful@英式.mp3")
        assertEquals("beautiful", plain.headword)
        assertNull(plain.readingKey)
        assertEquals("英式", plain.label)

        val ipa = parsed("beautiful【ˈbjuːtɪfəl】@美式.flac")
        assertEquals("beautiful", ipa.headword)
        assertEquals("ˈbjuːtɪfəl", ipa.readingKey)
        assertEquals("美式", ipa.label)
    }

    @Test
    fun unknownExtensionIsKeptAsPartOfTheName() {
        // An extension is not proof of playability, so nothing is decoded here;
        // the name is only split when a short alphanumeric suffix is present.
        val result = parsed("残る【のこる】@女声")
        assertEquals("残る", result.headword)
        assertEquals("女声", result.label)

        val bare = parsed("残る（のこる）@女声.mp3")
        assertEquals("残る（のこる）", bare.headword)
        assertNull(bare.readingKey)
    }

    @Test
    fun readingKeyIsUnicodeNfcNormalized() {
        val result = parsed("café【e\u0301】@英式.mp3")
        assertEquals("café", result.headword)
        assertEquals("\u00e9", result.readingKey)
    }

    @Test
    fun reportsMalformedNamesIndividually() {
        val cases = listOf(
            "残る【のこる.mp3" to "括号",
            "残るのこる】.mp3" to "括号",
            "【のこる】.mp3" to "缺少词条",
            "残る【】.mp3" to "读音为空",
            "残る【のこる】@.mp3" to "标签为空",
            "残る【のこる】後@女声.mp3" to "括号后",
            ".mp3" to "文件名为空",
        )
        cases.forEach { (name, expected) ->
            val result = parseSimpleRecordingName(name)
            assertTrue("expected malformed for $name, got $result", result is SimpleRecordingName.Malformed)
            val reason = (result as SimpleRecordingName.Malformed).reason
            assertTrue("reason for $name was $reason", reason.contains(expected))
        }
    }

    @Test
    fun reportsAmbiguousNamesIndividually() {
        val multipleReadings = parseSimpleRecordingName("残る【のこる】【のこる】.mp3")
        assertTrue(multipleReadings is SimpleRecordingName.Ambiguous)
        assertTrue(
            (multipleReadings as SimpleRecordingName.Ambiguous).reason.contains("读音"),
        )

        val multipleLabels = parseSimpleRecordingName("残る@女声@低音.mp3")
        assertTrue(multipleLabels is SimpleRecordingName.Ambiguous)
        assertTrue((multipleLabels as SimpleRecordingName.Ambiguous).reason.contains("@"))
    }

    @Test
    fun inventoryIgnoresFileOrderButCountsMultiplicity() {
        val female = SimpleRecordingIdentity(
            contentSha256 = "sha-female",
            normalizedForm = "残る",
            readingKey = "のこる",
            label = "女声",
        )
        val male = female.copy(contentSha256 = "sha-male", label = "男声")

        assertEquals(
            simpleInventory(listOf(female, male)),
            simpleInventory(listOf(male, female)),
        )
        assertNotEquals(
            simpleInventory(listOf(female)),
            simpleInventory(listOf(female, female)),
        )
        assertNotEquals(
            simpleInventory(listOf(female)),
            simpleInventory(listOf(female.copy(label = "男声"))),
        )
        assertNotEquals(
            simpleInventory(listOf(female)),
            simpleInventory(listOf(female.copy(readingKey = null))),
        )
        assertNotEquals(
            simpleInventory(listOf(female)),
            simpleInventory(listOf(female.copy(contentSha256 = "sha-other"))),
        )
        // The same bytes under a different headword are a different recording.
        assertNotEquals(
            simpleInventory(listOf(female)),
            simpleInventory(listOf(female.copy(normalizedForm = "明日"))),
        )
    }
}
