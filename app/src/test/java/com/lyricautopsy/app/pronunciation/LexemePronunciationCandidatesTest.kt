package com.lyricautopsy.app.pronunciation

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 17: the one resolver every speaker tap uses. Eligibility and ordering
 * are pure so a song card, a detail or a revealed answer can never disagree
 * about which local recording a headword should sound like.
 */
class LexemePronunciationCandidatesTest {
    @Test
    fun explicitStarWinsOverPersonalAndPackOrder() {
        val matches = resolve(
            reading = "のこる",
            personal = listOf(
                personal(uuid = "p-1", order = 0),
                personal(uuid = "p-2", order = 1, preferred = true),
            ),
            packRows = listOf(packRow(uuid = "pack-1", sourceOrder = 0)),
        )

        // The star is the learner's choice even though it is not first in order.
        assertEquals(listOf("p-2", "p-1", "pack-1"), matches.map { it.recordingUuid })
    }

    @Test
    fun personalRecordingsComeBeforePackRecordingsInLearnerOrder() {
        val matches = resolve(
            reading = "のこる",
            personal = listOf(
                personal(uuid = "p-late", order = 4),
                personal(uuid = "p-early", order = 1),
            ),
            packRows = listOf(packRow(uuid = "pack-1", sourceOrder = 0)),
        )

        assertEquals(listOf("p-early", "p-late", "pack-1"), matches.map { it.recordingUuid })
    }

    @Test
    fun packRecordingsFollowLanguagePriorityThenSourceOrderThenIdentity() {
        val matches = resolve(
            reading = "のこる",
            personal = emptyList(),
            packRows = listOf(
                packRow(uuid = "pack-b", priority = 1, sourceOrder = 0),
                packRow(uuid = "pack-a2", priority = 0, sourceOrder = 2),
                packRow(uuid = "pack-a1", priority = 0, sourceOrder = 1),
            ),
        )

        assertEquals(
            listOf("pack-a1", "pack-a2", "pack-b"),
            matches.map { it.recordingUuid },
        )
    }

    @Test
    fun packRecordingWithAnotherWrittenReadingIsExcluded() {
        // 明日 read あす must not silently sound like あした.
        val matches = resolve(
            reading = "あす",
            personal = emptyList(),
            packRows = listOf(packRow(uuid = "pack-ashita", readingKey = "あした")),
        )

        assertTrue(matches.isEmpty())
    }

    @Test
    fun entryWithoutReadingOffersLabelledVoicesThatAgreeOnOneReading() {
        val agreed = resolve(
            reading = null,
            personal = emptyList(),
            packRows = listOf(
                packRow(uuid = "pack-f", readingKey = "のこる", sourceOrder = 1),
                packRow(uuid = "pack-m", readingKey = "のこる", sourceOrder = 2),
            ),
        )
        assertEquals(listOf("pack-f", "pack-m"), agreed.map { it.recordingUuid })

        val competing = resolve(
            reading = null,
            personal = emptyList(),
            packRows = listOf(
                packRow(uuid = "pack-f", readingKey = "のこる", sourceOrder = 1),
                packRow(uuid = "pack-m", readingKey = "のころ", sourceOrder = 2),
            ),
        )
        // Two readings and no written reading on the entry: nothing automatic.
        assertTrue(competing.isEmpty())
    }

    @Test
    fun entryWithoutReadingIgnoresUnlabelledPackRecordings() {
        val matches = resolve(
            reading = "  ",
            personal = emptyList(),
            packRows = listOf(packRow(uuid = "pack-unlabelled", readingKey = null)),
        )

        assertTrue(matches.isEmpty())
    }

    @Test
    fun missingFileDropsTheCandidateEntirely() {
        val matches = resolve(
            reading = "のこる",
            personal = listOf(personal(uuid = "p-gone", order = 0)),
            packRows = listOf(packRow(uuid = "pack-1")),
            playable = { file -> file.name != "p-gone.mp3" },
        )

        assertEquals(listOf("pack-1"), matches.map { it.recordingUuid })
    }

    @Test
    fun personalAttachmentWithAnotherReadingStaysEligible() {
        // A deliberate personal pronunciation (のこって) belongs to its owner.
        val matches = resolve(
            reading = "のこる",
            personal = listOf(personal(uuid = "p-literal", order = 0, readingKey = "のこって")),
            packRows = emptyList(),
        )

        assertEquals(listOf("p-literal"), matches.map { it.recordingUuid })
        assertTrue(matches.single().personal)
    }

    @Test
    fun eachRecordingIdentityIsCountedOnce() {
        val matches = resolve(
            reading = "のこる",
            personal = listOf(personal(uuid = "shared", order = 0)),
            packRows = listOf(packRow(uuid = "shared")),
        )

        assertEquals(1, matches.size)
        // The personal attachment is the learner's own order, so it keeps the slot.
        assertTrue(matches.single().personal)
    }

    @Test
    fun disabledPackAndAbsentGenerationAreNotCandidates() {
        val matches = resolve(
            reading = "のこる",
            personal = emptyList(),
            packRows = listOf(
                packRow(uuid = "pack-disabled", enabled = false),
                packRow(uuid = "pack-absent", generation = null),
                packRow(uuid = "pack-present"),
            ),
        )

        assertEquals(listOf("pack-present"), matches.map { it.recordingUuid })
    }

    @Test
    fun readingKeyTrimsAndAppliesUnicodeNfc() {
        assertEquals("のこる", pronunciationReadingKey("  のこる "))
        // U+304B + U+3099 (decomposed) must equal the precomposed が.
        assertEquals(pronunciationReadingKey("か\u3099く"), pronunciationReadingKey("がく"))
        assertNull(pronunciationReadingKey("   "))
        assertNull(pronunciationReadingKey(null))
    }

    private fun resolve(
        reading: String?,
        personal: List<PersonalPronunciationRow>,
        packRows: List<PronunciationCandidateRow>,
        playable: (File) -> Boolean = { true },
    ): List<LexemePronunciationCandidate> = resolveLexemePronunciationCandidates(
        reading = reading,
        personal = personal,
        packRows = packRows,
        resolveFile = { relativePath -> File("/managed", relativePath) },
        playable = playable,
    )

    private fun personal(
        uuid: String,
        order: Int,
        preferred: Boolean = false,
        readingKey: String? = "のこる",
    ) = PersonalPronunciationRow(
        recordingUuid = uuid,
        label = "$uuid 录音",
        customLabel = null,
        readingKey = readingKey,
        relativePath = "personal/$uuid.mp3",
        sortOrder = order,
        preferred = preferred,
    )

    private fun packRow(
        uuid: String,
        readingKey: String? = "のこる",
        priority: Int = 0,
        sourceOrder: Int = 0,
        enabled: Boolean = true,
        generation: String? = "gen-1",
        preferred: Boolean = false,
    ) = PronunciationCandidateRow(
        recordingUuid = uuid,
        packUuid = "pack-$uuid",
        language = "ja",
        enabled = enabled,
        generation = generation,
        priority = priority,
        sourceOrder = sourceOrder,
        label = "$uuid 标准音",
        normalizedForm = "残る",
        readingKey = readingKey,
        relativePath = "packs/ja/gen-1/$uuid.mp3",
        durationMs = 800L,
        preferred = preferred,
    )
}
