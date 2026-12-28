package com.lyricautopsy.app.pronunciation

import androidx.room.ColumnInfo
import com.lyricautopsy.app.model.SupportedLanguage

/**
 * Ticket 16: one installed pack as the management surface sees it. Derived from
 * `pronunciation_packs` plus its installed recordings; `generation` is the
 * managed storage directory that a removal releases.
 */
data class ManagedPronunciationPack(
    @ColumnInfo(name = "packUuid") val packUuid: String,
    @ColumnInfo(name = "displayName") val displayName: String,
    @ColumnInfo(name = "packageId") val packageId: String?,
    @ColumnInfo(name = "enabled") val enabled: Boolean,
    @ColumnInfo(name = "priority") val priority: Int,
    @ColumnInfo(name = "generation") val generation: String?,
    @ColumnInfo(name = "recordingCount") val recordingCount: Int,
    @ColumnInfo(name = "totalBytes") val totalBytes: Long,
)

/**
 * Ticket 16: everything a removal preview needs for one language. Read-only.
 * `dictionaryTextBytes` is the stored text of this language's imported heads and
 * senses, i.e. the estimated saving of removing the whole imported dictionary.
 */
data class PackRemovalInventory(
    val language: String,
    val languageName: String,
    val dictionaryEntries: Int,
    val dictionaryTextBytes: Long,
    val dictionaryReceipts: Int,
    val dictionaryRevision: Long,
    val personalRecordings: Int,
    val packs: List<ManagedPronunciationPack>,
) {
    /** The imported dictionary is removable while it still has rows or receipts. */
    val dictionaryAvailable: Boolean
        get() = dictionaryEntries > 0 || dictionaryReceipts > 0
}

/**
 * Ticket 16: the exact removal the learner previewed. Audio and text are
 * separate scopes: removing audio keeps the merged dictionary, removing the
 * dictionary keeps the audio, and a joint removal names the whole imported
 * dictionary for the language plus each selected pack.
 */
data class PackRemovalPlan(
    val inventory: PackRemovalInventory,
    val dictionary: Boolean,
    val packUuids: Set<String>,
) {
    val selectedPacks: List<ManagedPronunciationPack>
        get() = inventory.packs.filter { it.packUuid in packUuids }

    /** Selected packs that disappeared since the inventory was read. */
    val unknownPackUuids: Set<String>
        get() = packUuids - inventory.packs.map { it.packUuid }.toSet()

    val namesDictionary: Boolean
        get() = dictionary && inventory.dictionaryAvailable

    val dictionaryName: String
        get() = "${inventory.languageName} · 整本导入词典"

    val dictionaryEntries: Int
        get() = if (namesDictionary) inventory.dictionaryEntries else 0

    val recordingsRemoved: Int
        get() = selectedPacks.sumOf { it.recordingCount }

    val estimatedSavingsBytes: Long
        get() = selectedPacks.sumOf { it.totalBytes } +
            if (namesDictionary) inventory.dictionaryTextBytes else 0L

    val hasSelection: Boolean
        get() = namesDictionary || selectedPacks.isNotEmpty()

    /** Names the whole imported dictionary and each selected pack. */
    val selectedNames: List<String>
        get() = buildList {
            if (namesDictionary) add(dictionaryName)
            selectedPacks.forEach { add(it.displayName) }
        }

    val confirmationLabel: String
        get() = selectedNames.joinToString(separator = "、")

    val blocker: String?
        get() = when {
            unknownPackUuids.isNotEmpty() -> "所选发音包已发生变化，请重新打开发音库。"
            dictionary && !inventory.dictionaryAvailable -> "该语言没有可移除的导入词典。"
            !hasSelection -> "请至少选择整本导入词典或一个发音包。"
            else -> null
        }
}

/** Ticket 16: pure removal planning over an already-read inventory. */
fun planPackRemoval(
    inventory: PackRemovalInventory,
    dictionary: Boolean,
    packUuids: Set<String>,
): PackRemovalPlan = PackRemovalPlan(
    inventory = inventory,
    dictionary = dictionary,
    packUuids = packUuids,
)

/** Ticket 16: what a confirmed removal actually released. */
data class PackRemovalSummary(
    val language: String,
    val removedPacks: Int = 0,
    val removedRecordings: Int = 0,
    val removedDictionaryEntries: Int = 0,
    val clearedDictionaryReceipts: Int = 0,
    val releasedBytes: Long = 0L,
    val personalRecordingsRetained: Int = 0,
) {
    val message: String
        get() {
            val parts = buildList {
                if (removedDictionaryEntries > 0 || clearedDictionaryReceipts > 0) {
                    add("整本导入词典 $removedDictionaryEntries 词")
                }
                if (removedPacks > 0) add("发音包 $removedPacks 个 · 录音 $removedRecordings 条")
            }
            return "已移除${parts.ifEmpty { listOf("所选内容") }.joinToString("、")}" +
                "，释放约 ${formatByteSize(releasedBytes)}；" +
                "内置词典、个人文件、学习记录与纠正保留。"
        }
}

sealed interface PackManagementOutcome {
    data object Updated : PackManagementOutcome

    data class Failed(val reason: String) : PackManagementOutcome
}

sealed interface PackRemovalOutcome {
    data class Removed(val summary: PackRemovalSummary) : PackRemovalOutcome

    /** The previewed inventory changed; nothing was written. */
    data class Stale(val reason: String) : PackRemovalOutcome

    data class Failed(val reason: String) : PackRemovalOutcome
}

/**
 * Ticket 16: ordering, disabling and removal for one language at a time.
 * Disabling only suspends eligibility; re-enabling restores the same state.
 * Removal releases the packs' managed storage and, when chosen, clears the
 * language's imported dictionary and its package receipts in one transaction.
 */
interface PronunciationPackManagement {
    suspend fun reorderPacks(
        language: String,
        orderedPackUuids: List<String>,
    ): PackManagementOutcome

    suspend fun setPackEnabled(packUuid: String, enabled: Boolean): PackManagementOutcome

    suspend fun removalInventory(language: String): PackRemovalInventory

    suspend fun removeSelection(plan: PackRemovalPlan): PackRemovalOutcome
}

internal fun languageDisplayName(language: String): String =
    SupportedLanguage.fromTag(language)?.displayName ?: language
