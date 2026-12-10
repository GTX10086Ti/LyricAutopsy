package com.lyricautopsy.app.migration

import com.lyricautopsy.app.review.ReviewRating
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue

/**
 * The current scheduling value of one lexeme, aggregated under its stable UUID.
 *
 * Exactly one row per reviewed lexeme — the database's `review_states` primary
 * key is the lexeme, so "one Review State per Lexeme, not one per song or
 * occurrence" is structural, and the section reproduces that shape instead of
 * inventing a per-occurrence one. [lexemeUuid] replaces the local `lexemeId`,
 * which is only a join key inside one installation. A lexeme the learner never
 * reviewed has no row here: no default `dueAt` is fabricated, because importing
 * an invented state would claim a review that never happened.
 *
 * [lastRating] is a `ReviewRating.storageKey` — the *final* judgement, not the
 * provisional recall-page one. [lastReviewedAt], [dueAt] and [updatedAt] are
 * epoch-millisecond instants copied verbatim, and [dueAt] is what lets the
 * restored library continue scheduling: it is the scheduler's own output, never
 * re-derived on export. [reviewCount] is the number of confirmed judgements.
 */
data class ExportedReviewState(
    val lexemeUuid: String,
    val lastRating: String,
    val lastReviewedAt: Long,
    val dueAt: Long,
    val reviewCount: Int,
    val updatedAt: Long,
)

/**
 * One judgement from the append-only history, aggregated under its lexeme's
 * stable UUID.
 *
 * [externalUuid] is the event's *own* stable identity, not the auto-increment
 * `eventId`: on a restore the row id means nothing and would re-attach the
 * judgement to whichever row took that number. It is kept even though the
 * enclosing array already implies a position, so a merge can recognise "this
 * judgement is already imported" instead of duplicating history.
 *
 * [initialRating]/[finalRating] are `ReviewRating.storageKey` values and
 * [wasRerated] records that they differed, exactly as the spec writes them: the
 * flag is redundant with the two ratings but is the recorded fact, and it is
 * preserved rather than re-derived so a reader can trust either.
 * [detailOpened] is independent of the rating pair and copied verbatim.
 * [occurredAt] is the confirmation instant (not a duration); the array order is
 * the sequence, so no reader has to sort.
 *
 * [responseTimeMs] is nullable and the null is meaningful: it means "recall
 * shown → first rating was not measured" (a legacy row or a restored session
 * without a display instant), which must never be written as `0`.
 * [schedulerVersion] is the algorithm that produced the state's `dueAt`,
 * preserved byte for byte — including the frozen `legacy` value of rows that
 * predate the column — because a later reader has to know which scheduler's
 * intervals it is continuing from.
 */
data class ExportedReviewEvent(
    val lexemeUuid: String,
    val externalUuid: String,
    val initialRating: String,
    val finalRating: String,
    val wasRerated: Boolean,
    val detailOpened: Boolean,
    val occurredAt: Long,
    val responseTimeMs: Long?,
    val schedulerVersion: String,
)

/** The two data sections T16.5 fills: current state and complete history. */
data class MigrationReviewExportSnapshot(
    val states: List<ExportedReviewState>,
    val events: List<ExportedReviewEvent>,
)

/**
 * Pure-Kotlin codec for the `reviewStates` and `reviewEvents` migration
 * sections.
 *
 * Each section is a JSON **array** string with a fixed key order, exactly as
 * T16.1's Manifest contract requires, so the same library always produces the
 * same bytes and therefore the same checksum. Readers reuse [MigrationJson]'s
 * strict helpers: a missing or mistyped field is rejected by name instead of
 * silently defaulting, because a wrong judgement in a backup is worse than a
 * refusal.
 *
 * The two sections are exported and read together: a state without its history
 * can still schedule, but a restore that kept only one of them would be a
 * partial review record, so [decodeSnapshot] demands both and [rejectionReason]
 * checks the rules that need whole rows. No local id (`lexemeId`, `eventId`) is
 * ever written, and no scheduling value is recomputed here — this codec only
 * copies.
 */
object MigrationReviewExport {
    /** The two sections T16.5 owns, in canonical order. */
    fun sectionsOf(
        snapshot: MigrationReviewExportSnapshot,
    ): LinkedHashMap<String, String> = linkedMapOf(
        MigrationSections.REVIEW_STATES to encodeReviewStates(snapshot.states),
        MigrationSections.REVIEW_EVENTS to encodeReviewEvents(snapshot.events),
    )

    fun encodeReviewStates(states: List<ExportedReviewState>): String = Json.write(
        JsonValue.Arr(
            states.map { state ->
                JsonValue.Obj(
                    linkedMapOf(
                        "lexemeUuid" to JsonValue.Str(state.lexemeUuid),
                        "lastRating" to JsonValue.Str(state.lastRating),
                        "lastReviewedAt" to JsonValue.Num(state.lastReviewedAt),
                        "dueAt" to JsonValue.Num(state.dueAt),
                        "reviewCount" to JsonValue.Num(state.reviewCount.toLong()),
                        "updatedAt" to JsonValue.Num(state.updatedAt),
                    ),
                )
            },
        ),
    )

    fun decodeReviewStates(text: String): List<ExportedReviewState> =
        Json.parse(text).asArray(MigrationSections.REVIEW_STATES).map { node ->
            val state = node.asObject("复习状态条目")
            ExportedReviewState(
                lexemeUuid = state.string("lexemeUuid"),
                lastRating = state.string("lastRating"),
                lastReviewedAt = state.long("lastReviewedAt"),
                dueAt = state.long("dueAt"),
                reviewCount = state.int("reviewCount"),
                updatedAt = state.long("updatedAt"),
            )
        }

    fun encodeReviewEvents(events: List<ExportedReviewEvent>): String = Json.write(
        JsonValue.Arr(
            events.map { event ->
                JsonValue.Obj(
                    linkedMapOf(
                        "lexemeUuid" to JsonValue.Str(event.lexemeUuid),
                        "externalUuid" to JsonValue.Str(event.externalUuid),
                        "occurredAt" to JsonValue.Num(event.occurredAt),
                        "initialRating" to JsonValue.Str(event.initialRating),
                        "finalRating" to JsonValue.Str(event.finalRating),
                        "wasRerated" to JsonValue.Bool(event.wasRerated),
                        "detailOpened" to JsonValue.Bool(event.detailOpened),
                        "responseTimeMs" to event.responseTimeMs.asJson(),
                        "schedulerVersion" to JsonValue.Str(event.schedulerVersion),
                    ),
                )
            },
        ),
    )

    fun decodeReviewEvents(text: String): List<ExportedReviewEvent> =
        Json.parse(text).asArray(MigrationSections.REVIEW_EVENTS).map { node ->
            val event = node.asObject("复习事件条目")
            ExportedReviewEvent(
                lexemeUuid = event.string("lexemeUuid"),
                externalUuid = event.string("externalUuid"),
                initialRating = event.string("initialRating"),
                finalRating = event.string("finalRating"),
                wasRerated = event.bool("wasRerated"),
                detailOpened = event.bool("detailOpened"),
                occurredAt = event.long("occurredAt"),
                responseTimeMs = event.nullableLong("responseTimeMs"),
                schedulerVersion = event.string("schedulerVersion"),
            )
        }

    /**
     * Reads both T16.5 sections out of a decoded package and refuses an
     * inconsistent one.
     *
     * A single section can only be read field by field, so the rules that need
     * whole rows — a repeated stable identity, a rating key this app cannot
     * resolve, an impossible timestamp — live in [rejectionReason], which is
     * shared with the export guard so export and import cannot disagree.
     *
     * A missing section is refused by name rather than treated as empty: state
     * and history are exported as a pair, so a package holding only one of them
     * is a partial review record. Callers that want to pre-check a package
     * (T17) should test both keys before calling this.
     */
    fun decodeSnapshot(sections: Map<String, String>): MigrationReviewExportSnapshot {
        val statesText = sections[MigrationSections.REVIEW_STATES]
            ?: throw JsonException(
                "迁移包缺少数据段 '${MigrationSections.REVIEW_STATES}'，无法还原复习进度",
            )
        val eventsText = sections[MigrationSections.REVIEW_EVENTS]
            ?: throw JsonException(
                "迁移包缺少数据段 '${MigrationSections.REVIEW_EVENTS}'，无法还原复习历史",
            )
        val snapshot = MigrationReviewExportSnapshot(
            states = decodeReviewStates(statesText),
            events = decodeReviewEvents(eventsText),
        )
        rejectionReason(snapshot)?.let { throw JsonException(it) }
        return snapshot
    }

    /**
     * The first thing that makes [snapshot] unusable as an exported review
     * layer, or null when its rows are consistent.
     *
     * Only *structure* is checked, never a judgement's content: a `legacy`
     * scheduler version, an empty one, or a lexeme with events but no state
     * (a state row deleted while its history stayed) is data and is preserved.
     * The hard rules are (1) every row must name a stable, non-blank lexeme, and
     * a Review State must appear at most once per lexeme — merging two states
     * would silently pick one `dueAt`; (2) every event identity must be
     * non-blank and appear once; (3) every rating must equal a
     * [ReviewRating.storageKey] exactly, because an unknown key would become an
     * unreadable judgement and a value like `" KNOW "` would be exported and
     * re-imported verbatim; (4) the four exported instants must be
     * positive epoch milliseconds and `reviewCount` must not be negative; and
     * (5) a measured response time must not be negative — `null` is still
     * allowed, since "not measured" is a legitimate state.
     */
    fun rejectionReason(snapshot: MigrationReviewExportSnapshot): String? {
        val seenStateUuids = HashSet<String>()
        for (state in snapshot.states) {
            if (state.lexemeUuid.isBlank()) {
                return "复习状态缺少非空 lexemeUuid：本地 row id 不能替代稳定身份导出"
            }
            if (!seenStateUuids.add(state.lexemeUuid)) {
                return "复习状态 lexemeUuid 重复：${state.lexemeUuid}" +
                    "（一个词条最多一个当前状态，合并会丢失其中一个 dueAt）"
            }
            if (!isKnownRating(state.lastRating)) {
                return "复习状态 ${state.lexemeUuid} 的 lastRating 必须是 " +
                    RatingKeys + "，收到 \"${state.lastRating}\""
            }
            if (state.lastReviewedAt <= 0L) {
                return "复习状态 ${state.lexemeUuid} 的 lastReviewedAt 必须是正数" +
                    "（epoch 毫秒），收到 ${state.lastReviewedAt}"
            }
            if (state.dueAt <= 0L) {
                return "复习状态 ${state.lexemeUuid} 的 dueAt 必须是正数（epoch 毫秒），" +
                    "收到 ${state.dueAt}"
            }
            if (state.updatedAt <= 0L) {
                return "复习状态 ${state.lexemeUuid} 的 updatedAt 必须是正数" +
                    "（epoch 毫秒），收到 ${state.updatedAt}"
            }
            if (state.reviewCount < 0) {
                return "复习状态 ${state.lexemeUuid} 的 reviewCount 不能为负数，" +
                    "收到 ${state.reviewCount}"
            }
        }

        val seenEventUuids = HashSet<String>()
        for (event in snapshot.events) {
            if (event.lexemeUuid.isBlank()) {
                return "复习事件缺少非空 lexemeUuid：本地 lexemeId 不能替代稳定身份导出"
            }
            if (event.externalUuid.isBlank()) {
                return "复习事件缺少非空 externalUuid：本地 eventId 不能替代稳定身份导出"
            }
            if (!seenEventUuids.add(event.externalUuid)) {
                return "复习事件 externalUuid 重复：${event.externalUuid}" +
                    "（重复导入会把同一次判断写两遍）"
            }
            if (!isKnownRating(event.initialRating)) {
                return "复习事件 ${event.externalUuid} 的 initialRating 必须是 " +
                    RatingKeys + "，收到 \"${event.initialRating}\""
            }
            if (!isKnownRating(event.finalRating)) {
                return "复习事件 ${event.externalUuid} 的 finalRating 必须是 " +
                    RatingKeys + "，收到 \"${event.finalRating}\""
            }
            if (event.occurredAt <= 0L) {
                return "复习事件 ${event.externalUuid} 的 occurredAt 必须是正数" +
                    "（epoch 毫秒），收到 ${event.occurredAt}"
            }
            if (event.responseTimeMs != null && event.responseTimeMs < 0L) {
                return "复习事件 ${event.externalUuid} 的 responseTimeMs 不能为负数，" +
                    "收到 ${event.responseTimeMs}（未测量应写 null，而不是 0 或负数）"
            }
        }
        return null
    }

    /**
     * AC4's restore shape for the current state: `lexemeUuid -> state`.
     *
     * A restore can therefore look up "what does this lexeme owe today?" by the
     * same stable identity the lexeme section and the history use, without a
     * second pass over the list and without any local id.
     *
     * The caller must pass a snapshot that already passed [rejectionReason]:
     * [associateBy] keeps the last row for a repeated `lexemeUuid`, so an
     * unchecked duplicate would silently overwrite the earlier `dueAt` instead
     * of being refused.
     */
    fun stateByLexemeUuid(
        states: List<ExportedReviewState>,
    ): Map<String, ExportedReviewState> = states.associateBy { it.lexemeUuid }

    /**
     * AC4's restore shape for the history: `lexemeUuid -> events in export
     * order`.
     *
     * The order is the array's, which the DAO wrote as `occurredAt` then row
     * order, so a restore appends the history in exactly the sequence it
     * happened. A lexeme with no events is simply absent from the map rather than
     * mapped to an empty list, so "has history" stays distinguishable.
     */
    fun eventsByLexemeUuid(
        events: List<ExportedReviewEvent>,
    ): Map<String, List<ExportedReviewEvent>> = events.groupBy { it.lexemeUuid }

    /**
     * Whether [value] is exactly a [ReviewRating.storageKey].
     *
     * Deliberately not [ReviewRating.fromStorageKey], which trims: an export that
     * accepted `" KNOW "` would write it back out verbatim and afterwards hold a
     * judgement the reader cannot resolve, while the rejection message claims
     * only `KNOW / FUZZY / FORGET` are allowed.
     */
    private fun isKnownRating(value: String): Boolean =
        ReviewRating.entries.any { it.storageKey == value }

    private val RatingKeys: String = ReviewRating.entries.joinToString(" / ") { it.storageKey }
}
