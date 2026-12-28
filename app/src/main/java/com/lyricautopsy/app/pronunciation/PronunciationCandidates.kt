package com.lyricautopsy.app.pronunciation

/**
 * Ticket 16: one installed-pack recording as candidate evidence. Enabled state,
 * priority, source order and the star are part of the evidence so a management
 * change is visible to the same resolver song cards, search and details use.
 */
data class PronunciationCandidateRow(
    val recordingUuid: String,
    val packUuid: String?,
    val language: String,
    val enabled: Boolean,
    val generation: String?,
    val priority: Int,
    val sourceOrder: Int,
    val label: String,
    val normalizedForm: String?,
    val readingKey: String?,
    val relativePath: String?,
    val durationMs: Long,
    val preferred: Boolean,
)

/**
 * Ticket 16: pack candidates stay eligible only while the pack is installed and
 * enabled and its managed file still exists. Ordering follows the language
 * priority, then the pack's source order, with the stable recording identity as
 * the tie-breaker. Each recording identity is counted once. A star is reported,
 * never rewritten here, so disabling a pack suspends it and re-enabling restores
 * it unchanged.
 */
fun eligiblePackCandidates(rows: List<PronunciationCandidateRow>): List<PronunciationCandidateRow> =
    rows.asSequence()
        .filter { row ->
            row.packUuid != null &&
                row.enabled &&
                row.generation != null &&
                !row.relativePath.isNullOrBlank()
        }
        .distinctBy { it.recordingUuid }
        .sortedWith(
            compareBy(
                { it.priority },
                { it.sourceOrder },
                { it.recordingUuid },
            ),
        )
        .toList()
