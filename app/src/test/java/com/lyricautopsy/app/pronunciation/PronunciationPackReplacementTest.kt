package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.data.PronunciationPackEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.model.SupportedLanguage
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 15 · pure classification for a whole-pack replacement: retained,
 * changed, removed and skipped recordings, the distinct loss count and the
 * explicit simple-ZIP target with its one-to-one compatible match.
 */
class PronunciationPackReplacementTest {
    private fun accepted(
        headword: String,
        reading: String? = "のこる",
        label: String = "女声",
        sha: String = "sha-a",
        bytes: Long = 10L,
        duration: Long = 200L,
        order: Int = 0,
    ) = PronunciationPackAcceptedRecording(
        sourceId = null,
        displayHeadword = headword,
        normalizedForm = headword,
        readingKey = reading,
        label = label,
        sourceOrder = order,
        audioPath = "audio/$headword.mp3",
        contentSha256 = sha,
        byteSize = bytes,
        durationMs = duration,
    )

    private fun planned(
        row: PronunciationPackAcceptedRecording,
        uuid: String,
        preserved: Boolean,
        changed: Boolean,
    ) = PlannedPronunciationRecording(
        accepted = row,
        recordingUuid = uuid,
        relativePath = "packs/ja/gen/$uuid.mp3",
        preservedExisting = preserved,
        copyFromArchive = !preserved,
        changedExisting = changed,
    )

    private fun existing(
        uuid: String,
        headword: String,
        sha: String = "sha-a",
        relativePath: String? = "packs/ja/gen/$uuid.mp3",
    ) = PronunciationRecordingEntity(
        recordingUuid = uuid,
        packUuid = "pack-1",
        sourceId = null,
        normalizedForm = headword,
        readingKey = "のこる",
        label = "女声",
        sourceOrder = 0,
        contentSha256 = sha,
        byteSize = 10L,
        durationMs = 200L,
        relativePath = relativePath,
    )

    @Test
    fun classifiesRetainedChangedAddedRemovedAndSkippedOnceEach() {
        val rows = listOf(
            existing("r1", "残る"),
            existing("r2", "残る"),
            existing("r3", "明日"),
            existing("r4", "生", relativePath = null),
        )
        val plan = listOf(
            planned(accepted("残る", sha = "sha-a"), "r1", preserved = true, changed = false),
            planned(accepted("残る", sha = "sha-b"), "r2", preserved = true, changed = true),
            planned(accepted("声"), "n1", preserved = false, changed = false),
        )
        val playable = { row: PronunciationRecordingEntity -> row.relativePath != null }

        val change = summarizeRecordingChange(rows, plan, skipped = 2, wasPlayable = playable)

        assertEquals(1, change.retained)
        assertEquals(1, change.changed)
        assertEquals(1, change.added)
        // r3 was playable and disappears; r4 was already broken and is not "lost".
        assertEquals(2, change.removed)
        assertEquals(1, change.lost)
        assertEquals(2, change.skipped)
    }

    @Test
    fun changedRecordingIsNotCountedAsLostAndUnchangedPlanLosesNothing() {
        val rows = listOf(existing("r1", "残る"), existing("r2", "明日"))
        val plan = listOf(
            planned(accepted("残る", sha = "sha-b"), "r1", preserved = true, changed = true),
            planned(accepted("明日", sha = "sha-c"), "r2", preserved = true, changed = true),
        )
        val change = summarizeRecordingChange(rows, plan, skipped = 0)

        assertEquals(0, change.retained)
        assertEquals(2, change.changed)
        assertEquals(0, change.added)
        assertEquals(0, change.removed)
        assertEquals(0, change.lost)
    }

    @Test
    fun eachPreviouslyPlayableRecordingIsLostOnceEvenWhenIdentitiesRepeat() {
        val rows = listOf(
            existing("r1", "残る", relativePath = "packs/ja/gen/r1.mp3"),
            existing("r5", "残る", relativePath = "packs/ja/gen/r5.mp3"),
        )
        val plan = listOf(
            planned(accepted("残る"), "r1", preserved = true, changed = false),
        )

        val change = summarizeRecordingChange(rows, plan, skipped = 0)

        assertEquals(1, change.retained)
        assertEquals(1, change.removed)
        assertEquals(1, change.lost)
    }

    @Test
    fun simplePreservationRefusesDuplicateInstalledCandidates() {
        val rows = listOf(
            existing("r1", "残る"),
            existing("r2", "残る").copy(label = "男声"),
        )
        val ordered = listOf(accepted("残る", label = "女声", sha = "sha-a", order = 0))

        val preserved = planSimplePreservation(ordered, rows)

        assertNull("duplicate old candidates are ambiguous", preserved.single())
    }

    @Test
    fun simplePreservationRefusesDuplicateNewCandidatesEvenWhenEachOldRowIsUnique() {
        val rows = listOf(existing("r1", "残る"))
        val ordered = listOf(
            accepted("残る", label = "女声", sha = "sha-a", order = 0),
            accepted("残る", label = "男声", sha = "sha-a", order = 1),
        )

        val preserved = planSimplePreservation(ordered, rows)

        assertEquals(listOf(null, null), preserved.map { it?.recordingUuid })
    }

    @Test
    fun simplePreservationCarriesPreferenceAcrossAUniqueMatchEvenWhenTheLabelChanges() {
        val rows = listOf(
            existing("r1", "残る", sha = "sha-a"),
            existing("r2", "明日", sha = "sha-b").copy(readingKey = "あした"),
        )
        val ordered = listOf(
            accepted("残る", label = "新女声", sha = "sha-a", order = 0),
            accepted("明日", label = "女声", sha = "sha-b", reading = "あした", order = 1),
        )

        val preserved = planSimplePreservation(ordered, rows)

        assertEquals(listOf("r1", "r2"), preserved.map { it?.recordingUuid })
    }

    @Test
    fun simplePreservationNeedsAudioContentAndKeysToAgree() {
        val rows = listOf(
            existing("r1", "残る", sha = "sha-a"),
            existing("r2", "残る", sha = "sha-b"),
        )
        val ordered = listOf(
            // Same file name is irrelevant: only content, headword and reading identify a row.
            accepted("残る", label = "女声", sha = "sha-b", order = 0),
            accepted("残る", label = "女声", sha = "sha-a", order = 1),
            accepted("残る", reading = "あした", label = "女声", sha = "sha-a", order = 2),
            accepted("明日", reading = "のこる", label = "女声", sha = "sha-a", order = 3),
        )

        val preserved = planSimplePreservation(ordered, rows)

        assertEquals(listOf("r2", "r1", null, null), preserved.map { it?.recordingUuid })
    }

    private fun candidate(
        packUuid: String,
        recordings: List<PronunciationRecordingEntity>,
        rootDir: File = File("build/tmp/pronunciation-test"),
    ) = ExistingInstalledPack(
        pack = PronunciationPackEntity(
            packUuid = packUuid,
            language = "ja",
            packageId = null,
            version = null,
            displayName = "个人收藏 $packUuid",
            enabled = true,
            priority = 0,
            generation = "gen-$packUuid",
        ),
        recordings = recordings,
        rootDir = rootDir,
    )

    @Test
    fun identicalInventoryPreselectsThatPackAsTheReplacementTarget() {
        val rows = listOf(existing("r1", "残る"), existing("r2", "明日"))
        val candidates = listOf(
            candidate("other", listOf(existing("x1", "生"))),
            candidate("match", rows),
        )
        val accepted = listOf(
            accepted("残る", sha = "sha-a"),
            accepted("明日", sha = "sha-a"),
        )

        assertEquals("match", defaultSimpleTargetPackUuid(candidates, accepted))
    }

    @Test
    fun differentInventoryHasNoImplicitTargetSoReplacementMustBeExplicit() {
        val rows = listOf(existing("r1", "残る"), existing("r2", "明日"))
        val candidates = listOf(candidate("installed", rows))
        val accepted = listOf(accepted("残る", sha = "sha-a"))

        assertNull(defaultSimpleTargetPackUuid(candidates, accepted))
    }

    @Test
    fun explicitTargetPlansRetentionRemovalAndLossAgainstThatPack() {
        val packRoot = File("build/tmp/pronunciation-target")
        packRoot.deleteRecursively()
        File(packRoot, "packs/ja/gen").mkdirs()
        File(packRoot, "packs/ja/gen/r1.mp3").writeBytes(byteArrayOf(1))
        File(packRoot, "packs/ja/gen/r2.mp3").writeBytes(byteArrayOf(2))
        val rows = listOf(
            existing("r1", "残る"),
            existing("r2", "明日"),
            existing("r3", "生", relativePath = "packs/ja/gen/missing.mp3"),
        )
        val preview = buildSimplePreview(
            language = SupportedLanguage.JAPANESE,
            archiveFileName = "个人收藏.zip",
            archivePath = "/tmp/个人收藏.zip",
            archivePrivateBytes = 0L,
            fileCount = 1,
            accepted = listOf(accepted("残る")),
            rejected = emptyList(),
            candidates = listOf(candidate("target", rows, packRoot)),
            targetPackUuid = "target",
            availableBytes = null,
            generateUuid = { "new-uuid" },
        )

        assertEquals("target", preview.selectedSimpleTargetUuid)
        assertEquals("target", preview.existingPack?.packUuid)
        assertEquals(1, preview.retained)
        assertEquals(0, preview.changedRecordings)
        assertEquals(0, preview.additions)
        assertEquals(2, preview.removals)
        assertEquals(1, preview.lostRecordings)
        assertTrue(preview.requiresWholePackConfirmation(ResourceComponentSelection.AUDIO_ONLY))
    }

    @Test
    fun noSelectedTargetKeepsEveryInstalledPackUntouched() {
        val rows = listOf(existing("r1", "残る"), existing("r2", "明日"))
        val preview = buildSimplePreview(
            language = SupportedLanguage.JAPANESE,
            archiveFileName = "新的个人收藏.zip",
            archivePath = "/tmp/新的个人收藏.zip",
            archivePrivateBytes = 0L,
            fileCount = 1,
            accepted = listOf(accepted("残る")),
            rejected = emptyList(),
            candidates = listOf(candidate("installed", rows)),
            targetPackUuid = null,
            availableBytes = null,
            generateUuid = { "new-uuid" },
        )

        assertNull(preview.selectedSimpleTargetUuid)
        assertNull(preview.existingPack)
        assertEquals(0, preview.removals)
        assertEquals(0, preview.lostRecordings)
        assertEquals(1, preview.additions)
        assertEquals(1, preview.simpleTargets.size)
        assertTrue(!preview.requiresWholePackConfirmation(ResourceComponentSelection.AUDIO_ONLY))
    }
}
