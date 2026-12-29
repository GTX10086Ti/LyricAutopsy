package com.lyricautopsy.app.pronunciation

import java.io.File

/**
 * Ticket 19: one row in **选择发音**. Preview and speaker taps both resolve
 * through the same ordered candidates; this projection adds source and duration
 * for the bottom sheet only.
 */
data class LexemePronunciationChoice(
    val recordingUuid: String,
    val label: String,
    val sourceLabel: String,
    val durationMs: Long,
    val preferred: Boolean,
    val personal: Boolean,
    val file: File,
)

fun LexemePronunciationChoice.toCandidate(): LexemePronunciationCandidate =
    LexemePronunciationCandidate(
        recordingUuid = recordingUuid,
        label = label,
        file = file,
        personal = personal,
        preferred = preferred,
    )

/** Ticket 19: explicit star per pronunciation target; preview never writes. */
interface LexemePronunciationPreferences {
    suspend fun setPreferred(
        owner: LexemePronunciationOwner,
        recordingUuid: String,
    ): PreferenceMutationResult

    suspend fun clearPreferred(
        owner: LexemePronunciationOwner,
        recordingUuid: String,
    ): PreferenceMutationResult
}

sealed interface PreferenceMutationResult {
    data object Updated : PreferenceMutationResult

    data class Failed(val reason: String) : PreferenceMutationResult
}