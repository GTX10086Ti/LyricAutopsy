package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Where a lexeme field or occurrence field came from.
 *
 * `DICTIONARY` values are copied from a language pack's dictionary data;
 * `GENERATED` values are produced locally by rules (tokenizer, lemmatizer) and
 * are not claims from a curated dictionary. `GENERATED` is not written yet: a
 * contextual (context-derived) meaning arrives with the later review tickets, so
 * the enum keeps the value instead of re-adding it then.
 */
enum class LexemeProvenance(val storageKey: String) {
    DICTIONARY("DICTIONARY"),
    GENERATED("GENERATED"),
    ;

    companion object {
        fun fromStorageKey(value: String?): LexemeProvenance? =
            entries.firstOrNull { it.storageKey == value?.trim() }
    }
}

/**
 * The learning/review unit. A lexeme may be a single word or a phrase/fixed
 * expression ([normalizedForm] then contains spaces).
 *
 * [externalUuid] is the stable identity for export/merge; [lexemeId] is only for
 * local joins. Several lexemes may share one `(language, normalizedForm)` head
 * form; exactly one peer per nonempty group is the designated recognition
 * default ([recognitionDefault] = 1), all other peers store NULL.
 *
 * First release merges homographs: a head form that is a noun in one line and a
 * verb in another is one lexeme whose `partOfSpeech` is whatever the first
 * extraction found. Splitting by POS is a later concern, not a per-line one.
 */
@Entity(
    tableName = "lexemes",
    indices = [
        Index(value = ["externalUuid"], name = "index_lexemes_external_uuid", unique = true),
        Index(
            value = ["language", "normalizedForm", "recognitionDefault"],
            name = "index_lexemes_recognition",
            unique = true,
        ),
    ],
)
data class LexemeEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val lexemeId: Long = 0L,
    @ColumnInfo(name = "externalUuid")
    val externalUuid: String,
    @ColumnInfo(name = "language")
    val language: String,
    /** Dictionary head form; the lexeme identity inside one language. */
    @ColumnInfo(name = "normalizedForm")
    val normalizedForm: String,
    /** Form shown to the learner (first surface or dictionary form). */
    @ColumnInfo(name = "displayForm")
    val displayForm: String,
    @ColumnInfo(name = "partOfSpeech")
    val partOfSpeech: String?,
    @ColumnInfo(name = "ipa")
    val ipa: String?,
    /**
     * Kana reading of the head form (Japanese). English lexemes leave it null and
     * carry [ipa] instead; the two are never filled with each other's data.
     */
    @ColumnInfo(name = "reading")
    val reading: String? = null,
    /**
     * Dictionary base meaning of the head form, identical for every occurrence.
     * A context-specific meaning lives on the occurrence, never here.
     */
    @ColumnInfo(name = "baseMeaning")
    val baseMeaning: String?,
    /** [LexemeProvenance] storage key of [baseMeaning]; null when there is none. */
    @ColumnInfo(name = "meaningSource")
    val meaningSource: String?,
    @ColumnInfo(name = "createdAt")
    val createdAt: Long,
    /** True for entries the learner created explicitly, false for extracted rows. */
    @ColumnInfo(name = "learnerCreated", defaultValue = "0")
    val learnerCreated: Boolean = false,
    /** Optional learner-written recall cue; never derived from gloss or reading. */
    @ColumnInfo(name = "recallCue")
    val recallCue: String? = null,
    /** Designated recognition default marker: 1 or NULL only; 0 is never valid. */
    @ColumnInfo(name = "recognitionDefault")
    val recognitionDefault: Int? = 1,
)

/**
 * A lexeme as it appears in one lyric line: the exact [surface], its offsets
 * inside the line's display text, its own language (independent from the
 * track primary language) and the best meaning currently available for this hit.
 *
 * **Offsets are relative to `LyricLineEntity.normalizedText`** — the text the
 * detail screen draws and highlights — not to the raw LRC line.
 *
 * [contextualMeaning] holds the best meaning available for this occurrence.
 * T06 fills it with the dictionary base gloss and labels the source as
 * [LexemeProvenance.DICTIONARY]; a context-derived sense (labelled GENERATED)
 * can replace it later without touching the dictionary layer on
 * [LexemeEntity.baseMeaning].
 *
 * `(lyricLineId, utf16Start, utf16End, legacySpanSlot)` is unique. Ordinary
 * writes always use slot 0, so one lyric line holds at most one occurrence per
 * exact UTF-16 range regardless of its lexeme. A nonzero [legacySpanSlot] is
 * allocated only by the v15 upgrade for pre-existing same-range collisions and
 * keeps those rows protected.
 */
@Entity(
    tableName = "occurrences",
    foreignKeys = [
        ForeignKey(
            entity = LexemeEntity::class,
            parentColumns = ["id"],
            childColumns = ["lexemeId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = LyricLineEntity::class,
            parentColumns = ["id"],
            childColumns = ["lyricLineId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["lexemeId"], name = "index_occurrences_lexemeId"),
        Index(
            value = ["lyricLineId", "utf16Start", "utf16End", "legacySpanSlot"],
            name = "index_occurrences_span",
            unique = true,
        ),
    ],
)
data class OccurrenceEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val occurrenceId: Long = 0L,
    @ColumnInfo(name = "lexemeId")
    val lexemeId: Long,
    @ColumnInfo(name = "lyricLineId")
    val lyricLineId: Long,
    @ColumnInfo(name = "language")
    val language: String,
    @ColumnInfo(name = "surface")
    val surface: String,
    @ColumnInfo(name = "utf16Start")
    val utf16Start: Int,
    @ColumnInfo(name = "utf16End")
    val utf16End: Int,
    @ColumnInfo(name = "contextualMeaning")
    val contextualMeaning: String?,
    /**
     * [LexemeProvenance] key of [contextualMeaning]; null when the occurrence has
     * no contextual meaning, which is the case for every extraction today.
     */
    @ColumnInfo(name = "provenance")
    val provenance: String?,
    @ColumnInfo(name = "createdAt")
    val createdAt: Long,
    /** True when the learner explicitly chose this occurrence's lexeme. */
    @ColumnInfo(name = "manuallyAssigned", defaultValue = "0")
    val manuallyAssigned: Boolean = false,
    /** Migration-only disambiguator for legacy same-range rows; ordinary writes use 0. */
    @ColumnInfo(name = "legacySpanSlot", defaultValue = "0")
    val legacySpanSlot: Long = 0L,
)
