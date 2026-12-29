package com.lyricautopsy.app.pronunciation

import java.io.File
import java.text.Normalizer

/**
 * Ticket 17: a personal recording linked to one lexeme's pronunciation target.
 * Personal files are owned by the target, so they stay eligible even when the
 * recording's own reading differs from the written reading.
 */
data class PersonalPronunciationRow(
    val recordingUuid: String,
    val label: String,
    val customLabel: String?,
    val readingKey: String?,
    val relativePath: String?,
    val sortOrder: Int,
    val preferred: Boolean,
)

/** Ticket 19: personal row with duration for the pronunciation chooser. */
data class PersonalPronunciationDetailRow(
    val recordingUuid: String,
    val label: String,
    val customLabel: String?,
    val readingKey: String?,
    val relativePath: String?,
    val sortOrder: Int,
    val preferred: Boolean,
    val durationMs: Long,
    val packDisplayName: String?,
)

/** Ticket 21: a managed personal file that can be linked to another owner. */
data class ShareablePersonalRecordingRow(
    val recordingUuid: String,
    val label: String,
    val durationMs: Long,
    val linkCount: Int,
)

fun PersonalPronunciationDetailRow.toPersonalRow(): PersonalPronunciationRow =
    PersonalPronunciationRow(
        recordingUuid = recordingUuid,
        label = label,
        customLabel = customLabel,
        readingKey = readingKey,
        relativePath = relativePath,
        sortOrder = sortOrder,
        preferred = preferred,
    )

/** The entry one speaker tap acts on; a spelling alone is never enough. */
data class LexemePronunciationOwner(
    val lexemeId: Long,
    val language: String,
    val normalizedForm: String,
    val reading: String?,
)

/** One local recording that may be played for an [LexemePronunciationOwner]. */
data class LexemePronunciationCandidate(
    val recordingUuid: String,
    val label: String,
    val file: File,
    val personal: Boolean,
    val preferred: Boolean,
)

/** Reading keys are trimmed and NFC-normalized; blank is missing. */
fun pronunciationReadingKey(value: String?): String? =
    value?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { Normalizer.normalize(it, Normalizer.Form.NFC) }

/**
 * Ticket 17: the ordered, actually playable recordings of one entry.
 *
 * Personal attachments belong to the owner and are always eligible while their
 * file is playable. Installed packs must agree on language, normalized headword
 * (already filtered by the query) and reading; an entry without a reading only
 * accepts labelled voices that agree on one distinct reading, and an unlabelled
 * pack file needs the explicit confirmation of a later ticket. Each recording
 * counts once. Ordering is the eligible star, then personal files in learner
 * order, then packs by language priority, source order and stable identity.
 */
fun resolveLexemePronunciationCandidates(
    reading: String?,
    personal: List<PersonalPronunciationRow>,
    packRows: List<PronunciationCandidateRow>,
    resolveFile: (String) -> File,
    playable: (File) -> Boolean,
    confirmedPackRows: List<PronunciationCandidateRow> = emptyList(),
    knownReadings: List<String?> = emptyList(),
): List<LexemePronunciationCandidate> {
    val personalMatches = personal
        .sortedWith(compareBy({ it.sortOrder }, { it.recordingUuid }))
        .mapIndexedNotNull { index, row ->
            val relativePath = row.relativePath?.takeIf { it.isNotBlank() }
                ?: return@mapIndexedNotNull null
            val file = resolveFile(relativePath)
            if (!playable(file)) return@mapIndexedNotNull null
            Ranked(
                candidate = LexemePronunciationCandidate(
                    recordingUuid = row.recordingUuid,
                    label = row.customLabel?.takeIf { it.isNotBlank() } ?: row.label,
                    file = file,
                    personal = true,
                    preferred = row.preferred,
                ),
                group = PERSONAL_GROUP,
                order = index,
            )
        }
    val combinedPackRows = matchingPackRows(packRows, reading, knownReadings) + confirmedPackRows
    val packMatches = eligiblePackCandidates(combinedPackRows)
        .mapIndexedNotNull { index, row ->
            val relativePath = row.relativePath?.takeIf { it.isNotBlank() }
                ?: return@mapIndexedNotNull null
            val file = resolveFile(relativePath)
            if (!playable(file)) return@mapIndexedNotNull null
            Ranked(
                candidate = LexemePronunciationCandidate(
                    recordingUuid = row.recordingUuid,
                    label = row.label,
                    file = file,
                    personal = false,
                    preferred = row.preferred,
                ),
                group = PACK_GROUP,
                order = index,
            )
        }
    return (personalMatches + packMatches)
        .sortedWith(
            compareByDescending<Ranked> { it.candidate.preferred }
                .thenBy { it.group }
                .thenBy { it.order }
                .thenBy { it.candidate.recordingUuid },
        )
        .map { it.candidate }
        .distinctBy { it.recordingUuid }
}

/**
 * Ticket 23: unlabelled pack recordings that cannot yet match automatically.
 * They are retained in their pack and offered for explicit confirmation on one
 * target only; confirmed rows never reappear here.
 */
fun pendingConfirmationPackRows(
    reading: String?,
    packRows: List<PronunciationCandidateRow>,
    knownReadings: List<String?>,
    confirmedRecordingUuids: Set<String>,
    resolveFile: (String) -> File,
    playable: (File) -> Boolean,
): List<PronunciationCandidateRow> {
    val entryKey = pronunciationReadingKey(reading)
    val knownKeys = knownReadingKeys(reading, knownReadings)
    val automaticUnlabelled = entryKey != null &&
        knownKeys.size == 1 &&
        entryKey in knownKeys
    return eligiblePackCandidates(packRows).filter { row ->
        pronunciationReadingKey(row.readingKey) == null &&
            !automaticUnlabelled &&
            row.recordingUuid !in confirmedRecordingUuids &&
            row.relativePath?.isNotBlank() == true &&
            playable(resolveFile(row.relativePath))
    }
}

/**
 * Ticket 23: pack rows whose reading matches the entry's written reading, plus
 * unlabelled rows when exactly one known reading exists and matches the entry.
 * Labelled voices for an entry without a reading still need one distinct reading.
 */
private fun matchingPackRows(
    rows: List<PronunciationCandidateRow>,
    reading: String?,
    knownReadings: List<String?>,
): List<PronunciationCandidateRow> {
    val eligible = eligiblePackCandidates(rows)
    val entryKey = pronunciationReadingKey(reading)
    val knownKeys = knownReadingKeys(reading, knownReadings)
    val unlabelledAutomatic = entryKey != null &&
        knownKeys.size == 1 &&
        entryKey in knownKeys
    if (entryKey != null) {
        return eligible.filter { row ->
            val key = pronunciationReadingKey(row.readingKey)
            if (key != null) key == entryKey else unlabelledAutomatic
        }
    }
    val labelled = eligible.filter { pronunciationReadingKey(it.readingKey) != null }
    val distinctReadings = labelled.mapNotNull { pronunciationReadingKey(it.readingKey) }.distinct()
    return if (distinctReadings.size == 1) labelled else emptyList()
}

private fun knownReadingKeys(reading: String?, knownReadings: List<String?>): Set<String> =
    (knownReadings + listOf(reading)).mapNotNull { pronunciationReadingKey(it) }.toSet()

private data class Ranked(
    val candidate: LexemePronunciationCandidate,
    val group: Int,
    val order: Int,
)

private const val PERSONAL_GROUP = 0
private const val PACK_GROUP = 1
