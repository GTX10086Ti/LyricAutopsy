package com.lyricautopsy.app.pronunciation

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/** Ticket 23: ambiguous readings, unlabelled evidence and suspension. */
class LexemePronunciationAmbiguousCandidatesTest {
    @Test
    fun trimmedNfcReadingMatchesWhileDisplayLabelIsPreserved() {
        val matches = resolve(
            reading = "  がく  ",
            packRows = listOf(
                packRow(
                    uuid = "nfc",
                    label = "女声・がく（甲）",
                    readingKey = " か\u3099く ",
                ),
            ),
        )
        assertEquals(listOf("nfc"), matches.map { it.recordingUuid })
        assertEquals("女声・がく（甲）", matches.single().label)
    }

    @Test
    fun explicitlyConfirmedAlternativePackReadingIsEligibleOnlyWhenPassed() {
        val pack = packRow(uuid = "ashita-pack", readingKey = "あした", label = "标准 あした")
        assertTrue(resolve(reading = "あす", packRows = listOf(pack)).isEmpty())

        val withConfirmation = resolveLexemePronunciationCandidates(
            reading = "あす",
            personal = emptyList(),
            packRows = listOf(pack),
            confirmedPackRows = listOf(pack),
            knownReadings = listOf("あす", "あした"),
            resolveFile = { File("/managed", it) },
            playable = { true },
        )
        assertEquals(listOf("ashita-pack"), withConfirmation.map { it.recordingUuid })
        assertFalse(withConfirmation.single().personal)
        assertFalse(withConfirmation.single().preferred)
    }

    @Test
    fun unlabelledSingleKnownReadingMatchesEntrySharingItIncludingTwoPeers() {
        val unlabelled = packRow(uuid = "unlabelled", readingKey = null, label = "未标注录音")
        val onePeer = resolveLexemePronunciationCandidates(
            reading = "あす",
            personal = emptyList(),
            packRows = listOf(unlabelled),
            knownReadings = listOf("あす"),
            resolveFile = { File("/managed", it) },
            playable = { true },
        )
        assertEquals(listOf("unlabelled"), onePeer.map { it.recordingUuid })

        val twoPeersSameReading = resolveLexemePronunciationCandidates(
            reading = " あ\u3059 ".trim(),
            personal = emptyList(),
            packRows = listOf(unlabelled),
            knownReadings = listOf("あす", " あす "),
            resolveFile = { File("/managed", it) },
            playable = { true },
        )
        assertEquals(1, twoPeersSameReading.size)
    }

    @Test
    fun unlabelledCompetingOffPageReadingsArePendingNotAutomatic() {
        val unlabelled = packRow(uuid = "unlabelled", readingKey = null)
        val pendingInput = listOf("あす", "あした")
        val aMatches = resolveLexemePronunciationCandidates(
            reading = "あす",
            personal = emptyList(),
            packRows = listOf(unlabelled),
            knownReadings = pendingInput,
            resolveFile = { File("/managed", it) },
            playable = { true },
        )
        assertTrue(aMatches.isEmpty())
        val pending = pendingConfirmationPackRows(
            reading = "あす",
            packRows = listOf(unlabelled),
            knownReadings = pendingInput,
            confirmedRecordingUuids = emptySet(),
            resolveFile = { File("/managed", it) },
            playable = { true },
        )
        assertEquals(listOf("unlabelled"), pending.map { it.recordingUuid })
    }

    @Test
    fun unlabelledWithoutEstablishedReadingOrEntryReadingNeedsConfirmation() {
        val unlabelled = packRow(uuid = "unlabelled", readingKey = null)
        val noReading = pendingConfirmationPackRows(
            reading = null,
            packRows = listOf(unlabelled),
            knownReadings = emptyList(),
            confirmedRecordingUuids = emptySet(),
            resolveFile = { File("/managed", it) },
            playable = { true },
        )
        assertEquals(listOf("unlabelled"), noReading.map { it.recordingUuid })

        // Entry without reading even when a peer established one: confirmation, not auto.
        val peerOnly = resolveLexemePronunciationCandidates(
            reading = null,
            personal = emptyList(),
            packRows = listOf(unlabelled),
            knownReadings = listOf("あす"),
            resolveFile = { File("/managed", it) },
            playable = { true },
        )
        assertTrue(peerOnly.isEmpty())
    }

    @Test
    fun pendingListExcludesAlreadyConfirmedDisabledAndConflictingLabelledRows() {
        val rows = listOf(
            packRow(uuid = "unlabelled-a", readingKey = null, priority = 1, sourceOrder = 0),
            packRow(uuid = "unlabelled-b", readingKey = null, priority = 0, sourceOrder = 5),
            packRow(uuid = "unlabelled-confirmed", readingKey = null),
            packRow(uuid = "labelled-other", readingKey = "あした"),
            packRow(uuid = "unlabelled-disabled", readingKey = null, enabled = false),
        ) + packRow(uuid = "unlabelled-a", readingKey = null)
        val pending = pendingConfirmationPackRows(
            reading = "あす",
            packRows = rows,
            knownReadings = listOf("あす", "あした"),
            confirmedRecordingUuids = setOf("unlabelled-confirmed"),
            resolveFile = { File("/managed", it) },
            playable = { it.name != "unlabelled-b.mp3" },
        )
        // unlabelled-b is not playable? use distinct names to prove uuid order instead
        val bEnabled = pendingConfirmationPackRows(
            reading = "あす",
            packRows = rows,
            knownReadings = listOf("あす", "あした"),
            confirmedRecordingUuids = setOf("unlabelled-confirmed"),
            resolveFile = { File("/managed", it) },
            playable = { true },
        )
        assertEquals(listOf("unlabelled-b", "unlabelled-a"), bEnabled.map { it.recordingUuid })
        assertTrue(pending.none { it.recordingUuid == "unlabelled-confirmed" })
    }

    @Test
    fun confirmedAndAutomaticAndPersonalDeduplicateWithStableOrderIndependentOfInputOrder() {
        val sharedPack = packRow(
            uuid = "pack-a",
            readingKey = "のこる",
            priority = 0,
            sourceOrder = 0,
        )
        val personalShared = PersonalPronunciationRow(
            recordingUuid = "pack-a",
            label = "个人共享",
            customLabel = "自定义标签",
            readingKey = "あした",
            relativePath = "personal/shared.mp3",
            sortOrder = 0,
            preferred = false,
        )
        val outOfOrderPacks = listOf(
            packRow(uuid = "pack-c", priority = 0, sourceOrder = 1),
            packRow(uuid = "pack-b", priority = 0, sourceOrder = 1),
            packRow(uuid = "pack-z", priority = 1, sourceOrder = 0),
            packRow(uuid = "star-disabled", preferred = true, enabled = false),
        )
        val forward = resolveLexemePronunciationCandidates(
            reading = "のこる",
            personal = listOf(personalShared, personal("p2", order = 2)),
            packRows = listOf(sharedPack) + outOfOrderPacks,
            confirmedPackRows = listOf(sharedPack, packRow("pack-b", priority = 0, sourceOrder = 1)),
            resolveFile = { File("/managed", it) },
            playable = { true },
        )
        val reversed = resolveLexemePronunciationCandidates(
            reading = "のこる",
            personal = listOf(personal("p2", order = 2), personalShared),
            packRows = (listOf(sharedPack) + outOfOrderPacks).reversed(),
            confirmedPackRows = listOf(packRow("pack-b", priority = 0, sourceOrder = 1), sharedPack).reversed(),
            resolveFile = { File("/managed", it) },
            playable = { true },
        )
        assertEquals(forward.map { it.recordingUuid }, reversed.map { it.recordingUuid })
        assertEquals(
            listOf("pack-a", "p2", "pack-b", "pack-c", "pack-z"),
            forward.map { it.recordingUuid },
        )
        assertEquals("自定义标签", forward.first().label)
        assertTrue(forward.first().personal)
        assertTrue(forward.none { it.preferred })
    }

    private fun resolve(
        reading: String?,
        personal: List<PersonalPronunciationRow> = emptyList(),
        packRows: List<PronunciationCandidateRow>,
    ) = resolveLexemePronunciationCandidates(
        reading = reading,
        personal = personal,
        packRows = packRows,
        resolveFile = { File("/managed", it) },
        playable = { true },
    )

    private fun personal(uuid: String, order: Int) = PersonalPronunciationRow(
        recordingUuid = uuid,
        label = "$uuid label",
        customLabel = null,
        readingKey = "のこる",
        relativePath = "personal/$uuid.mp3",
        sortOrder = order,
        preferred = false,
    )

    private fun packRow(
        uuid: String,
        readingKey: String? = "のこる",
        label: String = "$uuid label",
        priority: Int = 0,
        sourceOrder: Int = 0,
        enabled: Boolean = true,
        preferred: Boolean = false,
    ) = PronunciationCandidateRow(
        recordingUuid = uuid,
        packUuid = "pack-$uuid",
        language = "ja",
        enabled = enabled,
        generation = "gen-1",
        priority = priority,
        sourceOrder = sourceOrder,
        label = label,
        normalizedForm = "明日",
        readingKey = readingKey,
        relativePath = "packs/$uuid.mp3",
        durationMs = 800L,
        preferred = preferred,
    )
}
