package com.lyricautopsy.app.pronunciation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 16 · pure management rules: which installed recordings still produce
 * candidates after disabling, reordering or losing a pack, and what a removal
 * preview names, counts and estimates for pack-only, dictionary-only and joint
 * removal.
 */
class PackManagementTest {
    private fun candidate(
        uuid: String,
        packUuid: String? = "pack-a",
        enabled: Boolean = true,
        generation: String? = "gen-a",
        priority: Int = 0,
        sourceOrder: Int = 0,
        preferred: Boolean = false,
        relativePath: String? = "packs/ja/gen-a/$uuid.mp3",
    ) = PronunciationCandidateRow(
        recordingUuid = uuid,
        packUuid = packUuid,
        language = "ja",
        enabled = enabled,
        generation = generation,
        priority = priority,
        sourceOrder = sourceOrder,
        label = "女声",
        normalizedForm = "残る",
        readingKey = "のこる",
        relativePath = relativePath,
        durationMs = 240L,
        preferred = preferred,
    )

    private fun pack(
        uuid: String,
        name: String,
        priority: Int,
        recordings: Int,
        bytes: Long,
        enabled: Boolean = true,
    ) = ManagedPronunciationPack(
        packUuid = uuid,
        displayName = name,
        packageId = "lyricautopsy.ja.$uuid",
        enabled = enabled,
        priority = priority,
        generation = "gen-$uuid",
        recordingCount = recordings,
        totalBytes = bytes,
    )

    private fun inventory(
        dictionaryEntries: Int = 0,
        textBytes: Long = 0L,
        receipts: Int = 0,
        packs: List<ManagedPronunciationPack> = emptyList(),
    ) = PackRemovalInventory(
        language = "ja",
        languageName = "日语",
        dictionaryEntries = dictionaryEntries,
        dictionaryTextBytes = textBytes,
        dictionaryReceipts = receipts,
        dictionaryRevision = 7L,
        personalRecordings = 2,
        packs = packs,
    )

    @Test
    fun disabledPackProducesNoCandidatesAndReEnablingRestoresItsPreference() {
        val rows = listOf(
            candidate(uuid = "rec-a", packUuid = "pack-a", priority = 0, preferred = true),
            candidate(uuid = "rec-b", packUuid = "pack-b", priority = 1),
        )
        val first = eligiblePackCandidates(rows)
        assertEquals(listOf("rec-a", "rec-b"), first.map { it.recordingUuid })
        assertEquals(listOf(true, false), first.map { it.preferred })

        // Disabling pack-a suspends its recording without rewriting its star.
        val suspended = eligiblePackCandidates(
            rows.map { if (it.packUuid == "pack-a") it.copy(enabled = false) else it },
        )
        assertEquals(listOf("rec-b"), suspended.map { it.recordingUuid })
        assertTrue("重新启用前的星标必须保留", rows.first { it.recordingUuid == "rec-a" }.preferred)

        val restored = eligiblePackCandidates(rows)
        assertEquals("rec-a", restored.first().recordingUuid)
        assertTrue("重新启用恢复被挂起的偏好", restored.first().preferred)
    }

    @Test
    fun priorityThenSourceOrderThenIdentityDecideTheCandidateOrder() {
        val rows = listOf(
            candidate(uuid = "rec-b1", packUuid = "pack-b", priority = 1, sourceOrder = 0),
            candidate(uuid = "rec-a2", packUuid = "pack-a", priority = 0, sourceOrder = 2),
            candidate(uuid = "rec-a1", packUuid = "pack-a", priority = 0, sourceOrder = 1),
            candidate(uuid = "rec-a1-late", packUuid = "pack-a", priority = 0, sourceOrder = 1),
        )
        assertEquals(
            listOf("rec-a1", "rec-a2", "rec-b1"),
            eligiblePackCandidates(
                rows.filter { it.recordingUuid != "rec-a1-late" },
            ).map { it.recordingUuid },
        )

        // Reordering the same packs swaps the language priority order.
        val reordered = rows
            .filter { it.recordingUuid != "rec-a1-late" }
            .map { if (it.packUuid == "pack-a") it.copy(priority = 2) else it.copy(priority = 0) }
        assertEquals(
            listOf("rec-b1", "rec-a1", "rec-a2"),
            eligiblePackCandidates(reordered).map { it.recordingUuid },
        )
    }

    @Test
    fun duplicateIdentityIsCountedOnceAndUnplayableOrAbsentFilesNeverBecomeCandidates() {
        val rows = listOf(
            candidate(uuid = "rec-a"),
            candidate(uuid = "rec-a"),
            candidate(uuid = "rec-null-path", relativePath = null),
            candidate(uuid = "rec-absent-pack", generation = null),
            candidate(uuid = "rec-personal", packUuid = null),
            candidate(uuid = "rec-blank", relativePath = ""),
        )
        assertEquals(listOf("rec-a"), eligiblePackCandidates(rows).map { it.recordingUuid })
    }

    @Test
    fun packOnlyRemovalNamesEachSelectedPackAndReleasesItsBytes() {
        val inventory = inventory(
            dictionaryEntries = 12,
            textBytes = 900L,
            packs = listOf(
                pack("pack-a", "日语日常发音包", priority = 0, recordings = 5, bytes = 5_000L),
                pack("pack-b", "日语补充包", priority = 1, recordings = 3, bytes = 3_000L),
            ),
        )
        val plan = planPackRemoval(inventory, dictionary = false, packUuids = setOf("pack-b"))
        assertNull(plan.blocker)
        assertTrue(plan.hasSelection)
        assertEquals(listOf("日语补充包"), plan.selectedPacks.map { it.displayName })
        assertEquals(3, plan.recordingsRemoved)
        assertEquals(3_000L, plan.estimatedSavingsBytes)
        assertEquals(0, plan.dictionaryEntries)
        assertFalse(plan.namesDictionary)
        assertTrue(plan.confirmationLabel.contains("日语补充包"))
        assertFalse("只移除音频时不得点名词典", plan.confirmationLabel.contains("整本导入词典"))
    }

    @Test
    fun dictionaryOnlyRemovalNamesTheEntireImportedDictionaryAndKeepsAudio() {
        val inventory = inventory(
            dictionaryEntries = 12,
            textBytes = 900L,
            packs = listOf(pack("pack-a", "日语日常发音包", 0, 5, 5_000L)),
        )
        val plan = planPackRemoval(inventory, dictionary = true, packUuids = emptySet())
        assertNull(plan.blocker)
        assertEquals("日语 · 整本导入词典", plan.dictionaryName)
        assertEquals(12, plan.dictionaryEntries)
        assertEquals(900L, plan.estimatedSavingsBytes)
        assertEquals(0, plan.recordingsRemoved)
        assertEquals(emptyList<ManagedPronunciationPack>(), plan.selectedPacks)
        assertTrue(plan.confirmationLabel.contains("日语 · 整本导入词典"))
        assertFalse(plan.confirmationLabel.contains("日语日常发音包"))
    }

    @Test
    fun jointRemovalNamesTheWholeDictionaryAndEverySelectedPack() {
        val inventory = inventory(
            dictionaryEntries = 12,
            textBytes = 900L,
            packs = listOf(
                pack("pack-a", "日语日常发音包", 0, 5, 5_000L),
                pack("pack-b", "日语补充包", 1, 3, 3_000L),
                pack("pack-c", "日语未选包", 2, 1, 1_000L),
            ),
        )
        val plan = planPackRemoval(
            inventory,
            dictionary = true,
            packUuids = setOf("pack-a", "pack-b"),
        )
        assertNull(plan.blocker)
        assertEquals(
            listOf("日语 · 整本导入词典", "日语日常发音包", "日语补充包"),
            plan.selectedNames,
        )
        assertEquals(8, plan.recordingsRemoved)
        assertEquals(8_900L, plan.estimatedSavingsBytes)
        assertEquals(2, plan.inventory.personalRecordings)
    }

    @Test
    fun emptyOrUnknownSelectionIsBlockedInsteadOfSilentlyApplied() {
        val inventory = inventory(
            packs = listOf(pack("pack-a", "日语日常发音包", 0, 5, 5_000L)),
        )
        val empty = planPackRemoval(inventory, dictionary = false, packUuids = emptySet())
        assertFalse(empty.hasSelection)
        assertTrue(empty.blocker!!.contains("至少选择"))
        assertEquals(0L, empty.estimatedSavingsBytes)

        val unknown = planPackRemoval(inventory, dictionary = false, packUuids = setOf("pack-gone"))
        assertTrue("移除已不存在的发音包必须被拦下", unknown.blocker!!.contains("发音包"))
        assertFalse(unknown.hasSelection)

        val noDictionary = planPackRemoval(
            inventory(dictionaryEntries = 0, receipts = 0, packs = emptyList()),
            dictionary = true,
            packUuids = emptySet(),
        )
        assertTrue(noDictionary.blocker != null)
    }

    @Test
    fun dictionaryRemovalStaysAvailableWhenOnlyItsReceiptsRemain() {
        val inventory = inventory(dictionaryEntries = 0, textBytes = 0L, receipts = 1)
        val plan = planPackRemoval(inventory, dictionary = true, packUuids = emptySet())
        assertNull(plan.blocker)
        assertEquals(1, plan.inventory.dictionaryReceipts)
        assertEquals(0, plan.dictionaryEntries)
    }
}
