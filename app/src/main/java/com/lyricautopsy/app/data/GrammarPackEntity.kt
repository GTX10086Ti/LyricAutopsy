package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * First supported provenance for an imported Grammar Pack.
 *
 * The pack itself is produced by an external LLM request, exported as JSON and
 * imported back into the app; the app does not call a model itself. Storing the
 * literal string rather than an enum keeps old rows readable if a second source
 * is added later, and the detail screen shows it verbatim.
 */
const val GRAMMAR_PACK_SOURCE_EXTERNAL_LLM = "external-llm-request"

/**
 * Source-level metadata of the one Grammar Pack currently attached to a song.
 *
 * This is deliberately a source row, not a learner override: hidden points and
 * corrections stay in `hidden_grammar_points` / `user_overrides`, and a pack
 * replacement never writes there. [schemaVersion] is the pack document version
 * (see `GRAMMAR_PACK_SCHEMA_VERSION`), independent of the Room database version.
 */
data class GrammarPackMetadata(
    val schemaVersion: Int,
    val source: String,
    val model: String?,
    val promptVersion: String?,
    val explanationLanguage: String?,
    val lyricsFingerprint: String,
    val trackFingerprint: String,
    val primaryLanguage: String?,
    val batchIndex: Int?,
    val batchTotal: Int?,
    val packGeneratedAt: Long?,
)

/**
 * One song's currently imported Grammar Pack (v12).
 *
 * At most one row exists per `trackExternalUuid`: a re-import replaces the row
 * and its line/point children rather than accumulating packs. The external UUID
 * is used because it survives re-imports and library merges; the local track
 * `id` is never persisted here. Nullable metadata fields are copied from the
 * pack manifest without guessing a value, so provenance never claims more than
 * the model actually reported.
 */
@Entity(
    tableName = "grammar_packs",
    indices = [
        Index(
            value = ["trackExternalUuid", "versionUuid"],
            name = "index_grammar_packs_trackExternalUuid_versionUuid",
            unique = true,
        ),
    ],
)
data class GrammarPackEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "trackExternalUuid")
    val trackExternalUuid: String,
    @ColumnInfo(name = "schemaVersion")
    val schemaVersion: Int,
    @ColumnInfo(name = "source")
    val source: String,
    @ColumnInfo(name = "model")
    val model: String?,
    @ColumnInfo(name = "promptVersion")
    val promptVersion: String?,
    @ColumnInfo(name = "explanationLanguage")
    val explanationLanguage: String?,
    @ColumnInfo(name = "lyricsFingerprint")
    val lyricsFingerprint: String,
    @ColumnInfo(name = "trackFingerprint")
    val trackFingerprint: String,
    @ColumnInfo(name = "primaryLanguage")
    val primaryLanguage: String?,
    @ColumnInfo(name = "batchIndex")
    val batchIndex: Int?,
    @ColumnInfo(name = "batchTotal")
    val batchTotal: Int?,
    @ColumnInfo(name = "packGeneratedAt")
    val packGeneratedAt: Long?,
    @ColumnInfo(name = "importedAt")
    val importedAt: Long,
    /** Owned lyric version UUID; never the empty migration column default. */
    @ColumnInfo(name = "versionUuid", defaultValue = "")
    val versionUuid: String,
)

/**
 * One lyric line of a stored Grammar Pack.
 *
 * [lineKey] is the stable `language|text|ordinal` key of `lyric_lines`; the pack
 * is never joined to a line by auto-increment id, because a re-parse may reuse
 * the same lyric with a different local id. Text/hash/language are echoed from
 * the pack for provenance only: validation already happened before the write,
 * and this row must not be used to rewrite the lyric source.
 */
@Entity(
    tableName = "grammar_pack_lines",
    foreignKeys = [
        ForeignKey(
            entity = GrammarPackEntity::class,
            parentColumns = ["id"],
            childColumns = ["packId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["packId"], name = "index_grammar_pack_lines_packId"),
        Index(
            value = ["packId", "lineKey"],
            name = "index_grammar_pack_lines_packId_lineKey",
            unique = true,
        ),
    ],
)
data class GrammarPackLineEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "packId")
    val packId: Long,
    @ColumnInfo(name = "lineKey")
    val lineKey: String,
    @ColumnInfo(name = "lineOrder")
    val lineOrder: Int,
    @ColumnInfo(name = "text")
    val text: String?,
    @ColumnInfo(name = "textHash")
    val textHash: String?,
    @ColumnInfo(name = "language")
    val language: String?,
)

/**
 * One hint of a stored pack line.
 *
 * [pointKey] is the stable identity used by learner-facing override markers and
 * by re-import de-duplication: `<lineKey>#<type>#<quote>#<order>`. Each component
 * is percent-escaped (`%` first, then `#`) before joining, so a quote containing
 * a separator cannot collide with a different point. The key deliberately does
 * not contain a pack id or local row id, which would change on every re-import.
 */
@Entity(
    tableName = "grammar_pack_points",
    foreignKeys = [
        ForeignKey(
            entity = GrammarPackLineEntity::class,
            parentColumns = ["id"],
            childColumns = ["lineId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["lineId"], name = "index_grammar_pack_points_lineId"),
        Index(
            value = ["lineId", "pointKey"],
            name = "index_grammar_pack_points_lineId_pointKey",
            unique = true,
        ),
    ],
)
data class GrammarPackPointEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "lineId")
    val lineId: Long,
    @ColumnInfo(name = "type")
    val type: String,
    @ColumnInfo(name = "quote")
    val quote: String,
    @ColumnInfo(name = "explanation")
    val explanation: String,
    @ColumnInfo(name = "order")
    val order: Int,
    @ColumnInfo(name = "pointKey")
    val pointKey: String,
)

/** Stable point identity shared by the Room sink and its tests. */
fun grammarPointKey(lineKey: String, type: String, quote: String, order: Int): String {
    fun escape(value: String) = value.replace("%", "%25").replace("#", "%23")
    return listOf(lineKey, type, quote, order.toString()).joinToString("#", transform = ::escape)
}

/** One line (with only the points being written) passed to the DAO. */
data class GrammarLinePersistence(
    val lineKey: String,
    val lineOrder: Int,
    val text: String?,
    val textHash: String?,
    val language: String?,
    val points: List<GrammarPointPersistence>,
)

/** One point passed to the DAO; the sink maps its domain point to this shape. */
data class GrammarPointPersistence(
    val type: String,
    val quote: String,
    val explanation: String,
    val order: Int,
)
