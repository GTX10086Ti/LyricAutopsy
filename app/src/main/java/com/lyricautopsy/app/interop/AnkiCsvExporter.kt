package com.lyricautopsy.app.interop

import com.lyricautopsy.app.data.InteropExportDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.review.ReviewLexemeContext
import com.lyricautopsy.app.review.ReviewRating
import com.lyricautopsy.app.review.contextualSense
import com.lyricautopsy.app.review.dictionaryGloss
import com.lyricautopsy.app.review.orderReviewContexts
import javax.inject.Inject

/**
 * Read-only seam for the interop export. The DAO queries are one-shot suspend
 * reads: exporting a file must not put a database query in a composable, and
 * must never write to any table.
 */
interface AnkiCsvExportSource {
    suspend fun snapshot(): InteropExportSnapshot
}

/** UI adapter that preserves the whole-library source contract while limiting
 * a song-detail export to lexemes occurring in the selected song. */
class TrackScopedAnkiCsvExportSource(
    private val source: AnkiCsvExportSource,
    private val trackId: Long,
) : AnkiCsvExportSource {
    override suspend fun snapshot(): InteropExportSnapshot {
        val snapshot = source.snapshot()
        val contexts = snapshot.contexts.filter { it.trackId == trackId }
        val lexemeIds = contexts.mapTo(mutableSetOf()) { it.lexemeId }
        return InteropExportSnapshot(
            lexemes = snapshot.lexemes.filter { it.lexemeId in lexemeIds },
            contexts = contexts,
            states = snapshot.states.filter { it.lexemeId in lexemeIds },
            events = snapshot.events.filter { it.lexemeId in lexemeIds },
        )
    }
}


/** Room adapter over the dedicated read-only export DAO. */
class RoomAnkiCsvExportSource @Inject constructor(
    private val dao: InteropExportDao,
) : AnkiCsvExportSource {
    override suspend fun snapshot(): InteropExportSnapshot = dao.snapshot()
}

/**
 * Joins lexemes, cross-song contexts, the one Review State per lexeme and the
 * append-only Review Events into flat rows.
 *
 * The local `lexemeId` is only a join key: it never appears in a row. Contexts
 * reuse T12's [orderReviewContexts] rule and events are ordered by
 * `occurredAt` then local id (the id is only a tie-breaker, never exported).
 * Genuine contextual senses and dictionary glosses stay separate by reusing
 * the review helpers rather than re-deciding provenance here.
 */
fun buildAnkiCsvRows(snapshot: InteropExportSnapshot): List<AnkiCsvRow> {
    val contextsByLexeme = snapshot.contexts.groupBy { it.lexemeId }
    val statesByLexeme = snapshot.states.associateBy { it.lexemeId }
    val eventsByLexeme = snapshot.events.groupBy { it.lexemeId }
        .mapValues { (_, events) -> events.sortedWith(compareBy({ it.occurredAt }, { it.eventId })) }

    return snapshot.lexemes
        .sortedWith(
            compareBy<LexemeEntity> { it.language }
                .thenBy { it.normalizedForm }
                .thenBy { it.externalUuid }
                .thenBy { it.lexemeId },
        )
        .flatMap { lexeme ->
            val contexts = orderReviewContexts(
                contextsByLexeme[lexeme.lexemeId].orEmpty(),
                lexeme.language,
            )
            // A lexeme with no surviving occurrence still carries its stable ID
            // and review history; blank context cells say so explicitly rather
            // than inventing a surface or a lyric line.
            val selected: List<ReviewLexemeContext?> =
                if (contexts.isEmpty()) listOf(null) else contexts
            selected.map { context ->
                val sense = context?.contextualSense()
                val state = statesByLexeme[lexeme.lexemeId]
                AnkiCsvRow(
                    stableId = lexeme.externalUuid,
                    language = lexeme.language,
                    lemma = lexeme.normalizedForm,
                    surface = context?.surface.orEmpty(),
                    lyricLine = context?.lineText.orEmpty(),
                    trackTitle = context?.trackTitle.orEmpty(),
                    lineOrder = context?.lineOrder ?: 0,
                    utf16Start = context?.utf16Start ?: 0,
                    utf16End = context?.utf16End ?: 0,
                    contextualMeaning = sense,
                    contextualMeaningProvenance = sense?.let {
                        LexemeProvenance.GENERATED.storageKey
                    },
                    baseMeaning = context?.dictionaryGloss()
                        ?: lexeme.baseMeaning?.takeIf { it.isNotBlank() },
                    meaningSource = lexeme.meaningSource,
                    displayForm = lexeme.displayForm,
                    partOfSpeech = lexeme.partOfSpeech,
                    ipa = lexeme.ipa,
                    reading = lexeme.reading,
                    state = state?.let {
                        AnkiCsvReviewState(
                            lastRating = ReviewRating.fromStorageKey(it.lastRating)?.storageKey
                                ?: it.lastRating,
                            lastReviewedAt = it.lastReviewedAt,
                            dueAt = it.dueAt,
                            reviewCount = it.reviewCount,
                        )
                    },
                    events = eventsByLexeme[lexeme.lexemeId].orEmpty().map { event ->
                        AnkiCsvReviewEvent(
                            externalUuid = event.externalUuid,
                            occurredAt = event.occurredAt,
                            initialRating = ReviewRating.fromStorageKey(event.initialRating)
                                ?.storageKey ?: event.initialRating,
                            finalRating = ReviewRating.fromStorageKey(event.finalRating)
                                ?.storageKey ?: event.finalRating,
                            wasRerated = event.wasRerated,
                            detailOpened = event.detailOpened,
                            responseTimeMs = event.responseTimeMs,
                            schedulerVersion = event.schedulerVersion,
                        )
                    },
                )
            }
        }
}

/** One suspend call for the whole export; both UI paths write exactly this text. */
suspend fun exportAnkiCsv(source: AnkiCsvExportSource): String =
    encodeAnkiCsv(buildAnkiCsvRows(source.snapshot()))
