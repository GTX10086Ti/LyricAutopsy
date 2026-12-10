package com.lyricautopsy.app.interop

import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.ReviewEventEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.review.ReviewLexemeContext
import com.lyricautopsy.app.review.ReviewRating

/** Stable format name, kept separate from T16's `lyricautopsy-migration-package`. */
const val ANKI_CSV_EXPORT_FORMAT = "lyricautopsy-interop-anki-csv"

/** First version of the flat interoperability row set. */
const val ANKI_CSV_EXPORT_VERSION = 1

/** Machine-readable value of the `exportKind` column on every exported row. */
const val INTEROP_EXPORT_KIND = "interop-not-backup-v1"

/** The same warning is shown in the file, in the UI and in this constant. */
const val ANKI_CSV_NOT_BACKUP_NOTICE =
    "互操作快照，不是完整备份：不含音频、歌词时间轴、笔记 / 标签 / 隐藏 / 纠正、" +
        "Grammar Pack、语言包；不含 manifest、校验和、全量数据。" +
        "换机或灾备请使用 T16 完整迁移包（format: lyricautopsy-migration-package）。"

/** Import guidance for both spreadsheet tools and Anki's CSV text importer. */
const val ANKI_CSV_IMPORT_HINT =
    "CSV 首行是表头、逗号分隔、字段按 RFC 4180 加引号；Anki 导入时选择逗号分隔，" +
        "把 stableId 作为唯一标识，surface / lyricLine 作正面，contextualMeaning / baseMeaning 作背面。"

const val ANKI_CSV_FILE_NAME = "lyricautopsy-anki-csv.csv"

/** SAF `CreateDocument` MIME; no storage permission and no network is used. */
const val ANKI_CSV_MIME_TYPE = "text/csv"

/**
 * One append-only judgement, reduced to the fields an interop consumer needs.
 * [externalUuid] is the stable export identity from `ReviewEventEntity`, so a
 * consumer can de-duplicate events across exports; the local event id is never
 * written.
 */
data class AnkiCsvReviewEvent(
    val externalUuid: String,
    val occurredAt: Long,
    val initialRating: String,
    val finalRating: String,
    val wasRerated: Boolean,
    val detailOpened: Boolean,
    val responseTimeMs: Long?,
    val schedulerVersion: String,
)

/** The one-current-row-per-lexeme Review State (T11.7), in storage keys. */
data class AnkiCsvReviewState(
    val lastRating: String,
    val lastReviewedAt: Long,
    val dueAt: Long,
    val reviewCount: Int,
)

/**
 * One flat export row: one occurrence context of one lexeme.
 *
 * Local auto-increment ids are deliberately absent; [stableId] is the lexeme's
 * external UUID. [contextualMeaning] is only filled from
 * `ReviewLexemeContext.contextualSense()` (i.e. `GENERATED` provenance), while
 * [baseMeaning] comes from `dictionaryGloss()`. [events] is already append-only
 * history in `occurredAt` order.
 */
data class AnkiCsvRow(
    val stableId: String,
    val language: String,
    val lemma: String,
    val surface: String,
    val lyricLine: String,
    val trackTitle: String,
    val lineOrder: Int,
    val utf16Start: Int,
    val utf16End: Int,
    val contextualMeaning: String?,
    val contextualMeaningProvenance: String?,
    val baseMeaning: String?,
    val meaningSource: String?,
    val displayForm: String,
    val partOfSpeech: String?,
    val ipa: String?,
    val reading: String?,
    val state: AnkiCsvReviewState?,
    val events: List<AnkiCsvReviewEvent>,
)

/**
 * Read-only snapshot handed to the pure aggregator. It uses the existing Room
 * entities, so no new persistence model and no schema change is introduced.
 */
data class InteropExportSnapshot(
    val lexemes: List<LexemeEntity>,
    val contexts: List<ReviewLexemeContext>,
    val states: List<ReviewStateEntity> = emptyList(),
    val events: List<ReviewEventEntity> = emptyList(),
)

/**
 * Single source of truth for the exported column order, its meaning and its
 * encoding. The encoder writes exactly [entries] in this order and the UI's
 * field-mapping document is rendered from the same values, so the header and
 * the user-visible documentation cannot drift apart.
 *
 * Ratings use [ReviewRating.storageKey]; empty cells mean "not present" rather
 * than a fabricated zero. `reviewEvents` packs the full append-only history in
 * one cell so one context remains one Anki note/spreadsheet row.
 */
enum class CsvColumn(
    val header: String,
    /** Where the value comes from; shown verbatim in the field-mapping document. */
    val source: String,
    /** How the value is encoded; shown verbatim in the field-mapping document. */
    val encoding: String,
) {
    /** Machine-readable declaration that this file is not a backup. */
    EXPORT_KIND(
        "exportKind",
        "常量 INTEROP_EXPORT_KIND",
        "每行固定 $INTEROP_EXPORT_KIND；可机器读取的“非完整备份”声明",
    ) {
        override fun value(row: AnkiCsvRow) = INTEROP_EXPORT_KIND
    },

    /** Human-readable non-backup declaration carried inside the file itself. */
    NOT_BACKUP_NOTICE(
        "notBackupNotice",
        "常量 ANKI_CSV_NOT_BACKUP_NOTICE",
        "每行固定全文声明：互操作快照，不是完整备份，且列出不含的数据类别",
    ) {
        override fun value(row: AnkiCsvRow) = ANKI_CSV_NOT_BACKUP_NOTICE
    },

    /** Stable identity: external UUID, never the local database row id. */
    STABLE_ID(
        "stableId",
        "LexemeEntity.externalUuid",
        "原始 UUID 字符串；不得使用 LexemeEntity.lexemeId",
    ) {
        override fun value(row: AnkiCsvRow) = row.stableId
    },

    /** Occurrence language partition, including mixed-language songs. */
    LANGUAGE("language", "ReviewLexemeContext.languageTag", "语言标签，如 en / ja") {
        override fun value(row: AnkiCsvRow) = row.language
    },

    /** Dictionary head form / review identity inside a language. */
    LEMMA("lemma", "LexemeEntity.normalizedForm", "原始词条文本") {
        override fun value(row: AnkiCsvRow) = row.lemma
    },

    /** Exact form found in the lyric line. */
    SURFACE("surface", "OccurrenceEntity.surface", "原始歌词表面形式") {
        override fun value(row: AnkiCsvRow) = row.surface
    },

    /** Lyric line text; commas, quotes and newlines are RFC-4180 escaped. */
    LYRIC_LINE(
        "lyricLine",
        "ReviewLexemeContext.lineText（归一化歌词行）",
        "RFC 4180 CSV 转义；不含歌词时间轴",
    ) {
        override fun value(row: AnkiCsvRow) = row.lyricLine
    },

    /** Track title for a human reader; track identity stays out of the file. */
    TRACK_TITLE("trackTitle", "ReviewLexemeContext.trackTitle", "可为空则空字符串") {
        override fun value(row: AnkiCsvRow) = row.trackTitle
    },

    /** Stable ordering of lines inside one song. */
    LINE_ORDER("lineOrder", "ReviewLexemeContext.lineOrder", "十进制整数") {
        override fun value(row: AnkiCsvRow) = row.lineOrder.toString()
    },

    /** UTF-16 start offset inside the normalized line. */
    UTF16_START("utf16Start", "OccurrenceEntity.utf16Start", "十进制整数") {
        override fun value(row: AnkiCsvRow) = row.utf16Start.toString()
    },

    /** UTF-16 end offset inside the normalized line. */
    UTF16_END("utf16End", "OccurrenceEntity.utf16End", "十进制整数") {
        override fun value(row: AnkiCsvRow) = row.utf16End.toString()
    },

    /** Genuine per-line sense; a DICTIONARY copy is never written here. */
    CONTEXTUAL_MEANING(
        "contextualMeaning",
        "ReviewLexemeContext.contextualSense()",
        "仅 provenance=GENERATED 且非空时填值，否则空字符串",
    ) {
        override fun value(row: AnkiCsvRow) = row.contextualMeaning.orEmpty()
    },

    /** Explicit provenance of [CONTEXTUAL_MEANING]. */
    CONTEXTUAL_MEANING_PROVENANCE(
        "contextualMeaningProvenance",
        "ReviewLexemeContext.provenance",
        "GENERATED 或空字符串；DICTIONARY 复制值不算语境义",
    ) {
        override fun value(row: AnkiCsvRow) = row.contextualMeaningProvenance.orEmpty()
    },

    /** Dictionary gloss of the head form, deliberately separate from the sense. */
    BASE_MEANING(
        "baseMeaning",
        "ReviewLexemeContext.dictionaryGloss()",
        "词典基义；含 DICTIONARY 标记的 occurrence 复制值",
    ) {
        override fun value(row: AnkiCsvRow) = row.baseMeaning.orEmpty()
    },

    /** Where the dictionary base meaning came from. */
    MEANING_SOURCE(
        "meaningSource",
        "LexemeEntity.meaningSource",
        "LexemeProvenance.storageKey，如 DICTIONARY",
    ) {
        override fun value(row: AnkiCsvRow) = row.meaningSource.orEmpty()
    },

    /** Form shown to the learner. */
    DISPLAY_FORM("displayForm", "LexemeEntity.displayForm", "原始展示形式") {
        override fun value(row: AnkiCsvRow) = row.displayForm
    },

    /** Part of speech from the language pack. */
    PART_OF_SPEECH("partOfSpeech", "LexemeEntity.partOfSpeech", "可为空则空字符串") {
        override fun value(row: AnkiCsvRow) = row.partOfSpeech.orEmpty()
    },

    /** English IPA; never mixed with the Japanese kana reading. */
    IPA("ipa", "LexemeEntity.ipa", "可为空则空字符串") {
        override fun value(row: AnkiCsvRow) = row.ipa.orEmpty()
    },

    /** Japanese kana reading; never mixed with the English IPA. */
    READING("reading", "LexemeEntity.reading", "可为空则空字符串") {
        override fun value(row: AnkiCsvRow) = row.reading.orEmpty()
    },

    /** Current Review State's final rating. */
    LAST_RATING(
        "lastRating",
        "ReviewStateEntity.lastRating",
        "ReviewRating.storageKey（KNOW / FUZZY / FORGET）；无状态时空字符串",
    ) {
        override fun value(row: AnkiCsvRow) = row.state?.lastRating.orEmpty()
    },

    /** Confirmation instant of the last review, epoch milliseconds. */
    LAST_REVIEWED_AT(
        "lastReviewedAt",
        "ReviewStateEntity.lastReviewedAt",
        "epoch 毫秒十进制；无状态时空字符串",
    ) {
        override fun value(row: AnkiCsvRow) = row.state?.lastReviewedAt?.toString().orEmpty()
    },

    /** Next due instant, epoch milliseconds. */
    DUE_AT("dueAt", "ReviewStateEntity.dueAt", "epoch 毫秒十进制；无状态时空字符串") {
        override fun value(row: AnkiCsvRow) = row.state?.dueAt?.toString().orEmpty()
    },

    /** Number of confirmed reviews of the lexeme. */
    REVIEW_COUNT(
        "reviewCount",
        "ReviewStateEntity.reviewCount",
        "十进制整数；无状态时空字符串",
    ) {
        override fun value(row: AnkiCsvRow) = row.state?.reviewCount?.toString().orEmpty()
    },

    /** The whole append-only judgement history, ordered by occurredAt then id. */
    REVIEW_EVENTS(
        "reviewEvents",
        "ReviewEventDao.eventsForLexeme（append-only 历史）",
        "事件间 ;;，事件字段 |，顺序 occurredAt / id；字段：externalUuid|occurredAt|" +
            "initialRating|finalRating|wasRerated|detailOpened|responseTimeMs|schedulerVersion；" +
            "字符串中的 %、|、;、CR、LF 分别转义为 %25、%7C、%3B、%0D、%0A；未测时长为空字符串",
    ) {
        override fun value(row: AnkiCsvRow) = encodeReviewEvents(row.events)
    },
    ;

    /** One line of the user-visible field-mapping document. */
    fun describeSource(): String = "$header ← $source；编码：$encoding"

    abstract fun value(row: AnkiCsvRow): String
}

/** The field-mapping document shown in the export UI, derived from [CsvColumn]. */
fun fieldMappingDocument(): String = buildString {
    append("LyricAutopsy Anki/CSV 互操作字段映射（format=$ANKI_CSV_EXPORT_FORMAT，")
    append("version=$ANKI_CSV_EXPORT_VERSION）\n")
    CsvColumn.entries.forEach { append(it.describeSource()).append('\n') }
}
