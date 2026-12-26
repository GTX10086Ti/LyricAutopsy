package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * How well the learner already knows a lexeme.
 *
 * This is a *self-reported* familiarity label, not an SRS grade: it never moves a
 * review due date and never writes a Review State/Event row (that is the review
 * tickets' model). T09 only stores the learner's own judgement.
 */
enum class Familiarity(val storageKey: String) {
    UNKNOWN("UNKNOWN"),
    LEARNING("LEARNING"),
    KNOWN("KNOWN"),
    ;

    companion object {
        fun fromStorageKey(value: String?): Familiarity =
            entries.firstOrNull { it.storageKey == value?.trim() } ?: UNKNOWN
    }
}

/** Which generated/source field a user override replaces. */
enum class UserOverrideField(val storageKey: String) {
    /** Displayed meaning of a lexeme; the source `lexemes.baseMeaning` stays. */
    MEANING("MEANING"),

    /** English IPA pronunciation correction; never valid for a Japanese lexeme. */
    IPA("IPA"),

    /** Japanese kana reading correction; never valid for an English lexeme. */
    READING("READING"),
    ;

    /**
     * Ticket 10: a correction may only target a field its language actually has.
     * Meaning exists for both languages; IPA is English-only and kana reading is
     * Japanese-only. Writes with an incompatible language/field pair are refused
     * before anything is stored.
     */
    fun compatibleWith(language: String?): Boolean = when (this) {
        MEANING -> language == "en" || language == "ja"
        IPA -> language == "en"
        READING -> language == "ja"
    }

    companion object {
        fun fromStorageKey(value: String?): UserOverrideField? =
            entries.firstOrNull { it.storageKey == value?.trim() }
    }
}

/**
 * The learner's own content for one lexeme: note, familiarity and hidden flag.
 *
 * This table is **physically separate** from `lexemes` / `occurrences` /
 * `lyric_lines` / `language_packs`: nothing here is generated or imported, and a
 * write to it can never change a source row. A row exists only once the learner
 * edits something, so an untouched lexeme costs no storage.
 *
 * The foreign key cascades, so deleting a source lexeme removes its user content
 * instead of leaving an orphan; the reverse direction never happens.
 */
@Entity(
    tableName = "user_lexeme_content",
    foreignKeys = [
        ForeignKey(
            entity = LexemeEntity::class,
            parentColumns = ["id"],
            childColumns = ["lexemeId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class UserLexemeContentEntity(
    @PrimaryKey
    @ColumnInfo(name = "lexemeId")
    val lexemeId: Long,
    @ColumnInfo(name = "note")
    val note: String? = null,
    /** [Familiarity] storage key; defaults to [Familiarity.UNKNOWN]. */
    @ColumnInfo(name = "familiarity")
    val familiarity: String = Familiarity.UNKNOWN.storageKey,
    /** Hidden lexemes stay in the database and can be shown again on demand. */
    @ColumnInfo(name = "hidden")
    val hidden: Boolean = false,
    @ColumnInfo(name = "updatedAt")
    val updatedAt: Long,
)

/** A learner-defined tag; [name] is normalized (trimmed, single-spaced, lowercase). */
@Entity(
    tableName = "tags",
    indices = [Index(value = ["name"], name = "index_tags_name", unique = true)],
)
data class TagEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "tagId")
    val tagId: Long = 0L,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "createdAt")
    val createdAt: Long,
)

/**
 * Many-to-many between a lexeme and a tag.
 *
 * Both foreign keys cascade: a deleted lexeme loses its tag links, a deleted tag
 * loses its links to lexemes, and neither leaves a dangling row.
 */
@Entity(
    tableName = "lexeme_tags",
    primaryKeys = ["lexemeId", "tagId"],
    foreignKeys = [
        ForeignKey(
            entity = LexemeEntity::class,
            parentColumns = ["id"],
            childColumns = ["lexemeId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = TagEntity::class,
            parentColumns = ["tagId"],
            childColumns = ["tagId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["tagId"], name = "index_lexeme_tags_tagId")],
)
data class LexemeTagEntity(
    @ColumnInfo(name = "lexemeId")
    val lexemeId: Long,
    @ColumnInfo(name = "tagId")
    val tagId: Long,
)

/**
 * A correction of a *generated/imported* field for one lexeme.
 *
 * `(lexemeId, field)` is unique, so a lexeme has at most one override per field.
 * The override is read *instead of* the source value at display time; the source
 * column (e.g. `lexemes.baseMeaning`) is never updated, so removing the override
 * restores exactly what the dictionary pack produced.
 */
@Entity(
    tableName = "user_overrides",
    foreignKeys = [
        ForeignKey(
            entity = LexemeEntity::class,
            parentColumns = ["id"],
            childColumns = ["lexemeId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(
            value = ["lexemeId", "field"],
            name = "index_user_overrides_lexemeId_field",
            unique = true,
        ),
    ],
)
data class UserOverrideEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "overrideId")
    val overrideId: Long = 0L,
    @ColumnInfo(name = "lexemeId")
    val lexemeId: Long,
    /** [UserOverrideField] storage key. */
    @ColumnInfo(name = "field")
    val field: String,
    @ColumnInfo(name = "value")
    val value: String,
    @ColumnInfo(name = "updatedAt")
    val updatedAt: Long,
)

/**
 * A hidden grammar point.
 *
 * No Grammar Pack table exists yet (T13-T15), so this row is only a **marker**
 * keyed by the pack's stable identity: track external UUID plus the stable line
 * key and point key the pack will use. Storing the marker here keeps the
 * override layer separate from the pack data and lets the grammar tickets consume
 * it without a schema change.
 */
@Entity(
    tableName = "hidden_grammar_points",
    indices = [
        Index(
            value = ["trackExternalUuid", "versionUuid", "lineKey", "pointKey"],
            name = "index_hidden_grammar_points_track_version_line_point",
            unique = true,
        ),
    ],
)
data class HiddenGrammarPointEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "trackExternalUuid")
    val trackExternalUuid: String,
    @ColumnInfo(name = "lineKey")
    val lineKey: String,
    @ColumnInfo(name = "pointKey")
    val pointKey: String,
    @ColumnInfo(name = "createdAt")
    val createdAt: Long,
    /** Owned lyric version UUID; v1 markers map to the deterministic legacy scope. */
    @ColumnInfo(name = "versionUuid", defaultValue = "")
    val versionUuid: String,
)
