package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.data.TrackLibraryDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** One track's extraction failure; kept so the UI never fails silently. */
data class LexemeBackfillFailure(
    val trackId: Long,
    val reason: String,
)

/** Outcome of one idempotent whole-library pass. */
data class BackfillResult(
    val totalTracks: Int,
    val extractedTracks: Int,
    val skippedTracks: Int,
    val failedTracks: List<LexemeBackfillFailure> = emptyList(),
    val skippedLanguages: Set<String> = emptySet(),
) {
    val failedTrackCount: Int
        get() = failedTracks.size
}

/**
 * T11.1 prerequisite: fill lexemes for every imported track, not only tracks
 * the user happened to open in detail view.
 */
interface LibraryLexemeBackfill {
    suspend fun backfillAll(): BackfillResult
}

/**
 * Iterates the library once per startup and reuses the existing idempotent
 * extraction. A bad track is recorded and skipped instead of aborting the
 * batch; cancellation is never swallowed.
 */
@Singleton
class DefaultLibraryLexemeBackfill @Inject constructor(
    private val trackLibrary: TrackLibraryDataSource,
    private val extraction: LexemeExtraction,
) : LibraryLexemeBackfill {
    override suspend fun backfillAll(): BackfillResult {
        // Ticket 11: each Song is extracted for the exact active version tagged
        // by the library summary; a missing tag is an integrity failure, never
        // a fallback to the newest version.
        val tracks = trackLibrary.observeLibrary().first()
        var extractedTracks = 0
        var skippedTracks = 0
        val skippedLanguages = mutableSetOf<String>()
        val failures = mutableListOf<LexemeBackfillFailure>()

        for (track in tracks) {
            val versionUuid = track.activeVersionUuid
            if (versionUuid.isNullOrBlank()) {
                failures += LexemeBackfillFailure(
                    trackId = track.trackId,
                    reason = "Song ${track.trackId} has no active lyric version",
                )
                continue
            }
            when (val outcome = extractOne(track.trackId, versionUuid)) {
                is TrackOutcome.Extracted -> {
                    extractedTracks += 1
                    skippedLanguages += outcome.skipped
                }
                // No outstanding first-pass work (completed, upgraded or
                // restored version): neither an extraction nor a missing pack.
                is TrackOutcome.NotPending -> Unit
                is TrackOutcome.Skipped -> skippedTracks += 1
                is TrackOutcome.Failed -> failures += outcome.failure
            }
        }
        return BackfillResult(
            totalTracks = tracks.size,
            extractedTracks = extractedTracks,
            skippedTracks = skippedTracks,
            failedTracks = failures,
            skippedLanguages = skippedLanguages,
        )
    }

    /** Isolates one song's problem while keeping coroutine cancellation intact. */
    private suspend fun extractOne(trackId: Long, versionUuid: String): TrackOutcome = try {
        // Ticket 02: only outstanding first-pass work for the active version is
        // consumed; upgraded/restored/completed versions without a pending row
        // stay untouched.
        when (val result = extraction.finishInitialPass(trackId, versionUuid)) {
            is LexemeExtractionResult.Extracted -> TrackOutcome.Extracted(
                skipped = result.skippedLanguages.map { it.tag }.toSet(),
            )
            is LexemeExtractionResult.LanguagePackNotInstalled -> TrackOutcome.Skipped
            // The version changed after the library snapshot: skip without
            // creating work; the next pass targets the new active version.
            is LexemeExtractionResult.VersionNotActive -> TrackOutcome.Skipped
            // No pending work (already completed / upgraded / restored).
            is LexemeExtractionResult.NoPendingWork -> TrackOutcome.NotPending
            // A raced dictionary/input change leaves pending work retriable.
            is LexemeExtractionResult.Retryable -> TrackOutcome.Skipped
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (throwable: Exception) {
        TrackOutcome.Failed(
            LexemeBackfillFailure(
                trackId = trackId,
                reason = throwable.message?.takeIf { it.isNotBlank() }
                    ?: throwable::class.java.simpleName,
            ),
        )
    }

    private sealed interface TrackOutcome {
        data class Extracted(val skipped: Set<String>) : TrackOutcome
        data object NotPending : TrackOutcome
        data object Skipped : TrackOutcome
        data class Failed(val failure: LexemeBackfillFailure) : TrackOutcome
    }
}
