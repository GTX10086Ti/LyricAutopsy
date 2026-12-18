package com.lyricautopsy.app.usercontent

import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.HiddenGrammarPointEntity
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.UserContentDao
import com.lyricautopsy.app.data.UserLexemeContentEntity
import com.lyricautopsy.app.data.UserOverrideEntity
import com.lyricautopsy.app.data.UserOverrideField
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import javax.inject.Inject

/** Outcome of applying an export file. */
sealed interface UserContentRestoreResult {
    /**
     * Every entry in the file named a local lexeme. [lexemeCount] counts only
     * lexemes that actually received content, a tag or a correction — an entry
     * carrying nothing is not a restored lexeme.
     */
    data class Restored(val lexemeCount: Int) : UserContentRestoreResult

    /**
     * Some entries named lexemes this installation does not know (a different
     * song set, or a lexeme removed since the export). Those are skipped and
     * counted instead of failing the whole restore.
     */
    data class PartiallyRestored(
        /** Lexemes that actually received content, a tag or a correction. */
        val restoredLexemeCount: Int,
        val skippedLexemeCount: Int,
    ) : UserContentRestoreResult

    /** Unreadable or unsupported file; nothing was written. */
    data class Rejected(val reason: String) : UserContentRestoreResult
}

/** Counts visible in a song transfer preview. Shared lexemes are protected. */
data class UserContentTransferPreview(
    val lexemeCount: Int,
    val noteCount: Int,
    val tagCount: Int,
    val meaningCorrectionCount: Int,
    val protectedSharedLexemeCount: Int,
    val available: Boolean = true,
)

/** Read-only impact of a candidate transfer file before the learner confirms. */
data class UserContentTransferFilePreview(
    val compatible: Boolean,
    val reason: String? = null,
    val lexemeCount: Int = 0,
    val noteCount: Int = 0,
    val tagCount: Int = 0,
    val meaningCorrectionCount: Int = 0,
    val skippedCount: Int = 0,
)

/**
 * Read/write seam over the user-content/override layer.
 *
 * **Writes** touch only the user tables: `user_lexeme_content`, `tags`,
 * `lexeme_tags`, `user_overrides` and `hidden_grammar_points`. No call here can
 * update a lyric line, a lexeme, an occurrence or a language pack, so a note, a
 * tag, a hidden flag or a correction is always an addition beside the source
 * data — never a mutation of it.
 *
 * **Restore** reads `lexemes` for one purpose only: turning the file's stable
 * `externalUuid` into the local row id it belongs to. It never reads or writes a
 * source *field* (no meaning, no form, no timing), so applying a file can never
 * overwrite generated or imported data.
 *
 * Scope: this is the local export/restore of user content only. A full
 * migration (preview, merge-vs-replace choice, manifest/checksums, clearing
 * tombstones) belongs to the later export/migration tickets and is deliberately
 * not attempted here.
 */
interface UserContentRepository {
    fun observeContent(lexemeId: Long): Flow<LexemeUserContent?>

    fun observeTags(lexemeId: Long): Flow<List<String>>

    fun observeOverride(lexemeId: Long, field: UserOverrideField): Flow<String?>

    /**
     * Hidden lexemes of one track, `DISTINCT` across its occurrences.
     *
     * Test seam: the detail screen filters from [observeTrackUserContent] (one
     * projection for the whole song), so this narrower query is currently only
     * exercised by tests; it is kept because it is the cheapest read for a
     * caller that only needs the hidden set.
     */
    fun observeHiddenLexemeIds(trackId: Long): Flow<Set<Long>>

    /** Flat projection of every lexeme of one track plus its user content. */
    fun observeTrackUserContent(trackId: Long): Flow<Map<Long, LexemeUserContent>>

    suspend fun setNote(lexemeId: Long, note: String?)

    suspend fun setFamiliarity(lexemeId: Long, familiarity: Familiarity)

    suspend fun setHidden(lexemeId: Long, hidden: Boolean)

    /** Trims, collapses inner whitespace and lowercases; blank names are ignored. */
    suspend fun addTag(lexemeId: Long, name: String)

    suspend fun removeTag(lexemeId: Long, name: String)

    /** Stores a correction; a blank value clears it instead of storing emptiness. */
    suspend fun setOverride(lexemeId: Long, field: UserOverrideField, value: String?)

    suspend fun clearOverride(lexemeId: Long, field: UserOverrideField)

    /**
     * A hidden grammar point is a marker keyed by the pack's stable keys and
     * one exact `(trackExternalUuid, versionUuid)` scope. The version must be
     * non-blank; a normal write on an existing Song requires verified ownership
     * of that version. An unbound marker may only use the deterministic legacy
     * scope (the Song UUID) before its Song exists.
     */
    suspend fun setGrammarPointHidden(
        trackExternalUuid: String,
        versionUuid: String,
        lineKey: String,
        pointKey: String,
        hidden: Boolean,
    )

    /**
     * Clears every hidden grammar point of one exact Song/version pair (T13/T15).
     *
     * Deleting a version's Grammar Pack clears that version's markers in the
     * same user action, because the markers are a separate override table with
     * no foreign key to the pack: left behind, they would be orphans and a
     * re-import of the same version would silently inherit the old hidden set.
     * Other versions' markers stay untouched.
     */
    suspend fun clearHiddenGrammarPoints(trackExternalUuid: String, versionUuid: String)

    suspend fun hiddenGrammarPoints(): List<ExportedHiddenGrammarPoint>

    /** Versioned JSON of the whole user layer, addressed by external UUID. */
    suspend fun exportJson(exportedAt: Long): String

    /**
     * Applies an export file in one transaction. A malformed or unsupported file
     * is [UserContentRestoreResult.Rejected] and writes nothing.
     */
    suspend fun restoreJson(text: String): UserContentRestoreResult

    /** Counts only transferable content for one song; shared lexemes are excluded. */
    suspend fun previewTrackTransfer(trackId: Long): UserContentTransferPreview =
        UserContentTransferPreview(0, 0, 0, 0, 0, available = false)

    /** Existing JSON envelope/UUID matching, restricted to private lexemes of one song. */
    suspend fun exportTrackJson(trackId: Long, exportedAt: Long): String =
        error("本机暂不支持本曲内容移转")

    /** Read-only parse and scope check; no user tables are touched. */
    suspend fun previewTrackRestore(trackId: Long, text: String): UserContentTransferFilePreview =
        UserContentTransferFilePreview(compatible = false, reason = "本机暂不支持本曲内容移转")

    /** Applies note/tag/meaning corrections only to private lexemes in the selected song. */
    suspend fun restoreTrackJson(trackId: Long, text: String): UserContentRestoreResult =
        UserContentRestoreResult.Rejected("本机暂不支持本曲内容移转")
}

/** Hilt-bound implementation; the only place user content is persisted. */
class UserContentRepositoryImpl @Inject constructor(
    private val userContentDao: UserContentDao,
    private val lexemeDao: LexemeDao,
) : UserContentRepository {

    override fun observeContent(lexemeId: Long): Flow<LexemeUserContent?> =
        userContentDao.observeContent(lexemeId).map { entity ->
            entity?.let {
                LexemeUserContent(
                    lexemeId = it.lexemeId,
                    note = it.note,
                    familiarity = Familiarity.fromStorageKey(it.familiarity),
                    hidden = it.hidden,
                )
            }
        }

    override fun observeTags(lexemeId: Long): Flow<List<String>> =
        userContentDao.observeTagNames(lexemeId)

    override fun observeOverride(
        lexemeId: Long,
        field: UserOverrideField,
    ): Flow<String?> = userContentDao.observeOverride(lexemeId, field.storageKey)

    override fun observeHiddenLexemeIds(trackId: Long): Flow<Set<Long>> =
        userContentDao.observeHiddenLexemeIds(trackId).map { it.toSet() }

    override fun observeTrackUserContent(trackId: Long): Flow<Map<Long, LexemeUserContent>> =
        combine(
            // The correction fields are parameters, never literals in the SQL.
            userContentDao.observeTrackContentRowsWithPronunciation(
                trackId = trackId,
                meaningField = UserOverrideField.MEANING.storageKey,
                ipaField = UserOverrideField.IPA.storageKey,
                readingField = UserOverrideField.READING.storageKey,
            ),
            userContentDao.observeTrackTagRows(trackId),
        ) { rows, tagRows ->
            val tagsByLexeme = tagRows.groupBy({ it.lexemeId }, { it.name })
            rows.associate { row ->
                row.lexemeId to LexemeUserContent(
                    lexemeId = row.lexemeId,
                    note = row.note,
                    familiarity = Familiarity.fromStorageKey(row.familiarity),
                    // A lexeme without a content row has no hidden flag at all.
                    hidden = row.hidden == true,
                    tags = tagsByLexeme[row.lexemeId].orEmpty().sorted(),
                    meaningOverride = row.meaningOverride,
                    ipaOverride = row.ipaOverride,
                    readingOverride = row.readingOverride,
                )
            }
        }

    override suspend fun setNote(lexemeId: Long, note: String?) {
        val normalized = note?.trim()?.takeIf { it.isNotEmpty() }
        userContentDao.writeContent(lexemeId, now()) { it.copy(note = normalized) }
    }

    override suspend fun setFamiliarity(lexemeId: Long, familiarity: Familiarity) {
        userContentDao.writeContent(lexemeId, now()) { it.copy(familiarity = familiarity.storageKey) }
    }

    override suspend fun setHidden(lexemeId: Long, hidden: Boolean) {
        userContentDao.writeContent(lexemeId, now()) { it.copy(hidden = hidden) }
    }

    override suspend fun addTag(lexemeId: Long, name: String) {
        val normalized = normalizeTag(name) ?: return
        userContentDao.attachTag(lexemeId, normalized, now())
    }

    override suspend fun removeTag(lexemeId: Long, name: String) {
        val normalized = normalizeTag(name) ?: return
        userContentDao.deleteLexemeTag(lexemeId, normalized)
    }

    override suspend fun setOverride(
        lexemeId: Long,
        field: UserOverrideField,
        value: String?,
    ) {
        requireCompatibleField(lexemeId, field)
        val normalized = value?.trim()?.takeIf { it.isNotEmpty() }
        if (normalized == null) {
            // An empty correction is not a correction: clear instead of storing "".
            userContentDao.deleteOverride(lexemeId, field.storageKey)
            return
        }
        val rowId = userContentDao.upsertOverride(
            UserOverrideEntity(
                lexemeId = lexemeId,
                field = field.storageKey,
                value = normalized,
                updatedAt = now(),
            ),
        )
        require(rowId >= 0L) { "无法保存字段 ${field.storageKey} 的纠正" }
    }

    override suspend fun clearOverride(lexemeId: Long, field: UserOverrideField) {
        requireCompatibleField(lexemeId, field)
        userContentDao.deleteOverride(lexemeId, field.storageKey)
    }

    /**
     * Ticket 10: refuses a field that the lexeme's language does not have
     * (IPA for Japanese, READING for English) or an unknown lexeme, before any
     * row is touched.
     */
    private suspend fun requireCompatibleField(lexemeId: Long, field: UserOverrideField) {
        val language = userContentDao.lexemeLanguage(lexemeId)
            ?: throw IllegalArgumentException("词条 $lexemeId 不存在，无法保存纠正")
        require(field.compatibleWith(language)) {
            "字段 ${field.storageKey} 不适用于语言 $language"
        }
    }

    override suspend fun setGrammarPointHidden(
        trackExternalUuid: String,
        versionUuid: String,
        lineKey: String,
        pointKey: String,
        hidden: Boolean,
    ) {
        require(trackExternalUuid.isNotBlank()) { "Hidden grammar marker needs a Song UUID" }
        require(versionUuid.isNotBlank()) { "Hidden grammar marker needs a nonblank version UUID" }
        if (hidden) {
            if (userContentDao.trackExistsByExternalUuid(trackExternalUuid)) {
                // A normal grammar write requires verified ownership of the version.
                require(userContentDao.versionOwnedByTrackUuid(trackExternalUuid, versionUuid)) {
                    "Lyric version $versionUuid is not owned by Song $trackExternalUuid"
                }
            } else {
                // A marker may be stored before its Song exists; only the
                // deterministic legacy scope (the Song UUID) is allowed unbound.
                require(versionUuid == trackExternalUuid) {
                    "Unbound hidden grammar marker must use the legacy Song scope"
                }
            }
            userContentDao.insertHiddenGrammarPoint(
                HiddenGrammarPointEntity(
                    trackExternalUuid = trackExternalUuid,
                    lineKey = lineKey,
                    pointKey = pointKey,
                    createdAt = now(),
                    versionUuid = versionUuid,
                ),
            )
        } else {
            // Only the exact pair's marker is removed; other versions' hidden
            // hints for the same line/point stay hidden for their own owner.
            userContentDao.deleteHiddenGrammarPoint(trackExternalUuid, versionUuid, lineKey, pointKey)
        }
    }

    override suspend fun clearHiddenGrammarPoints(trackExternalUuid: String, versionUuid: String) {
        require(versionUuid.isNotBlank()) { "Hidden grammar marker needs a nonblank version UUID" }
        userContentDao.deleteHiddenGrammarPointsForVersion(trackExternalUuid, versionUuid)
    }

    override suspend fun hiddenGrammarPoints(): List<ExportedHiddenGrammarPoint> =
        userContentDao.exportHiddenGrammarPoints().map {
            ExportedHiddenGrammarPoint(
                trackExternalUuid = it.trackExternalUuid,
                lineKey = it.lineKey,
                pointKey = it.pointKey,
                // The stored column is already the exact (Song, version)
                // scope (migration backfills legacy rows); no second fallback
                // is applied on export. restoreJson defensively refuses a
                // blank versionUuid before writing.
                versionUuid = it.versionUuid,
            )
        }

    override suspend fun exportJson(exportedAt: Long): String {
        // Union of every lexeme that owns *something*; an entry is created only
        // for content, tags or a correction, never for an untouched lexeme.
        val entries = linkedMapOf<String, ExportBuilder>()

        userContentDao.exportContentRows().forEach { row ->
            val meaningful = row.note != null || row.hidden ||
                row.familiarity != Familiarity.UNKNOWN.storageKey
            if (!meaningful) return@forEach
            entries.getOrPut(row.externalUuid, ::ExportBuilder).apply {
                note = row.note
                familiarity = row.familiarity
                hidden = row.hidden
            }
        }
        userContentDao.exportTagRows().forEach { row ->
            entries.getOrPut(row.externalUuid, ::ExportBuilder).tags += row.name
        }
        userContentDao.exportOverrideRows().forEach { row ->
            if (row.field == UserOverrideField.MEANING.storageKey) {
                entries.getOrPut(row.externalUuid, ::ExportBuilder).meaningOverride = row.value
            }
        }

        val document = UserContentExportDocument(
            exportedAt = exportedAt,
            lexemes = entries.entries
                .sortedBy { it.key }
                .map { (externalUuid, builder) ->
                    ExportedLexemeContent(
                        externalUuid = externalUuid,
                        note = builder.note,
                        familiarity = builder.familiarity,
                        hidden = builder.hidden,
                        tags = builder.tags.sorted(),
                        meaningOverride = builder.meaningOverride,
                    )
                },
            hiddenGrammarPoints = hiddenGrammarPoints(),
        )
        return encodeUserContent(document)
    }

    override suspend fun restoreJson(text: String): UserContentRestoreResult {
        val document = when (val decoded = decodeUserContent(text)) {
            is UserContentDecode.Rejected -> return UserContentRestoreResult.Rejected(decoded.reason)
            is UserContentDecode.Valid -> decoded.document
        }

        val contents = mutableListOf<UserLexemeContentEntity>()
        val tags = mutableListOf<Pair<Long, String>>()
        val overrides = mutableListOf<UserOverrideEntity>()
        var skipped = 0
        val timestamp = now()

        for (entry in document.lexemes) {
            val lexeme = lexemeDao.findByExternalUuid(entry.externalUuid)
            if (lexeme == null) {
                // Unknown to this installation: skip and count, never invent a row.
                skipped++
                continue
            }
            val familiarity = Familiarity.fromStorageKey(entry.familiarity)
            val note = entry.note?.trim()?.takeIf { it.isNotEmpty() }
            if (note != null || entry.hidden || familiarity != Familiarity.UNKNOWN) {
                contents += UserLexemeContentEntity(
                    lexemeId = lexeme.lexemeId,
                    note = note,
                    familiarity = familiarity.storageKey,
                    hidden = entry.hidden,
                    updatedAt = timestamp,
                )
            }
            entry.tags.forEach { tag ->
                normalizeTag(tag)?.let { tags += lexeme.lexemeId to it }
            }
            entry.meaningOverride?.trim()?.takeIf { it.isNotEmpty() }?.let { value ->
                overrides += UserOverrideEntity(
                    lexemeId = lexeme.lexemeId,
                    field = UserOverrideField.MEANING.storageKey,
                    value = value,
                    updatedAt = timestamp,
                )
            }
        }

        // A hidden grammar point needs no local row to exist: it is already keyed
        // by the pack's stable identity and its version scope, so it restores
        // even before a pack exists. The decoder already mapped v1 markers to the
        // legacy scope and rejected v2 markers without a non-blank versionUuid.
        if (document.hiddenGrammarPoints.any { it.versionUuid.isBlank() }) {
            return UserContentRestoreResult.Rejected("隐藏语法点缺少版本标识，未写入任何内容")
        }
        val hiddenPoints = document.hiddenGrammarPoints.map {
            HiddenGrammarPointEntity(
                trackExternalUuid = it.trackExternalUuid,
                lineKey = it.lineKey,
                pointKey = it.pointKey,
                createdAt = timestamp,
                versionUuid = it.versionUuid,
            )
        }

        // Only lexemes that really changed count: the transaction reports the
        // distinct lexemes it wrote, so an entry naming a local lexeme but
        // carrying nothing (no content, no tag, no correction) is not reported
        // as "restored" — the number matches what the database now holds.
        val restored = userContentDao.applyRestore(
            contents = contents,
            tags = tags,
            overrides = overrides,
            hiddenGrammarPoints = hiddenPoints,
            now = timestamp,
        )
        return if (skipped == 0) {
            UserContentRestoreResult.Restored(restored)
        } else {
            UserContentRestoreResult.PartiallyRestored(restored, skipped)
        }
    }

    override suspend fun previewTrackTransfer(trackId: Long): UserContentTransferPreview {
        val content = userContentDao.exportContentRowsForTrack(trackId)
            .filter { it.note?.isNotBlank() == true }
        val tags = userContentDao.exportTagRowsForTrack(trackId)
        val overrides = userContentDao.exportOverrideRowsForTrack(trackId)
            .filter { it.field == UserOverrideField.MEANING.storageKey && it.value.isNotBlank() }
        return UserContentTransferPreview(
            lexemeCount = (content.map { it.externalUuid } + tags.map { it.externalUuid } +
                overrides.map { it.externalUuid }).toSet().size,
            noteCount = content.count { it.note != null },
            tagCount = tags.size,
            meaningCorrectionCount = overrides.size,
            protectedSharedLexemeCount = userContentDao.sharedLexemesWithTransferableContent(trackId).size,
            available = true,
        )
    }

    override suspend fun exportTrackJson(trackId: Long, exportedAt: Long): String {
        val entries = linkedMapOf<String, ExportBuilder>()
        userContentDao.exportContentRowsForTrack(trackId).forEach { row ->
            if (row.note.isNullOrBlank()) return@forEach
            entries.getOrPut(row.externalUuid, ::ExportBuilder).apply {
                note = row.note
            }
        }
        userContentDao.exportTagRowsForTrack(trackId).forEach { row ->
            entries.getOrPut(row.externalUuid, ::ExportBuilder).tags += row.name
        }
        userContentDao.exportOverrideRowsForTrack(trackId).forEach { row ->
            if (row.field == UserOverrideField.MEANING.storageKey && row.value.isNotBlank()) {
                entries.getOrPut(row.externalUuid, ::ExportBuilder).meaningOverride = row.value
            }
        }
        return encodeUserContent(
            UserContentExportDocument(
                exportedAt = exportedAt,
                lexemes = entries.entries.sortedBy { it.key }.map { (uuid, builder) ->
                    ExportedLexemeContent(
                        externalUuid = uuid,
                        note = builder.note,
                        tags = builder.tags.sorted(),
                        meaningOverride = builder.meaningOverride,
                    )
                },
            ),
        )
    }

    override suspend fun previewTrackRestore(
        trackId: Long,
        text: String,
    ): UserContentTransferFilePreview {
        val document = when (val decoded = decodeUserContent(text)) {
            is UserContentDecode.Rejected -> return UserContentTransferFilePreview(
                compatible = false,
                reason = decoded.reason,
            )
            is UserContentDecode.Valid -> decoded.document
        }
        val safeIds = userContentDao.privateLexemeIdsForTrack(trackId).toSet()
        var skipped = 0
        val applicable = document.lexemes.mapNotNull { entry ->
            val lexeme = lexemeDao.findByExternalUuid(entry.externalUuid)
            if (lexeme == null || lexeme.lexemeId !in safeIds) {
                skipped++
                null
            } else entry
        }
        return UserContentTransferFilePreview(
            compatible = true,
            lexemeCount = applicable.count { it.note?.isNotBlank() == true ||
                it.tags.any { tag -> normalizeTag(tag) != null } ||
                it.meaningOverride?.isNotBlank() == true },
            noteCount = applicable.count { it.note?.isNotBlank() == true },
            tagCount = applicable.sumOf { entry ->
                entry.tags.mapNotNull(::normalizeTag).distinct().size
            },
            meaningCorrectionCount = applicable.count { it.meaningOverride?.isNotBlank() == true },
            skippedCount = skipped,
        )
    }

    override suspend fun restoreTrackJson(
        trackId: Long,
        text: String,
    ): UserContentRestoreResult {
        val document = when (val decoded = decodeUserContent(text)) {
            is UserContentDecode.Rejected -> return UserContentRestoreResult.Rejected(decoded.reason)
            is UserContentDecode.Valid -> decoded.document
        }
        // Recheck scope immediately before resolving writes. Shared lexemes are globally visible,
        // so they are deliberately protected from a song-scoped transfer.
        val safeIds = userContentDao.privateLexemeIdsForTrack(trackId).toSet()
        val contents = mutableListOf<UserLexemeContentEntity>()
        val tags = mutableListOf<Pair<Long, String>>()
        val overrides = mutableListOf<UserOverrideEntity>()
        var skipped = 0
        val namedIds = document.lexemes.mapNotNull { entry ->
            lexemeDao.findByExternalUuid(entry.externalUuid)?.lexemeId
        }.toSet()
        val timestamp = now()
        for (entry in document.lexemes) {
            val lexeme = lexemeDao.findByExternalUuid(entry.externalUuid)
            if (lexeme == null || lexeme.lexemeId !in safeIds) {
                skipped++
                continue
            }
            val note = entry.note?.trim()?.takeIf { it.isNotEmpty() }
            if (note != null) {
                contents += UserLexemeContentEntity(
                    lexemeId = lexeme.lexemeId,
                    note = note,
                    familiarity = Familiarity.UNKNOWN.storageKey,
                    hidden = false,
                    updatedAt = timestamp,
                )
            }
            entry.tags.forEach { tag -> normalizeTag(tag)?.let { tags += lexeme.lexemeId to it } }
            entry.meaningOverride?.trim()?.takeIf { it.isNotEmpty() }?.let { value ->
                overrides += UserOverrideEntity(
                    lexemeId = lexeme.lexemeId,
                    field = UserOverrideField.MEANING.storageKey,
                    value = value,
                    updatedAt = timestamp,
                )
            }
        }
        val result = userContentDao.applyTrackTransfer(
            trackId = trackId,
            notes = contents,
            tags = tags,
            overrides = overrides,
            namedLexemeIds = namedIds,
            now = timestamp,
        )
        skipped = maxOf(skipped, result.skippedLexemeCount)
        return if (skipped == 0) UserContentRestoreResult.Restored(result.restoredLexemeCount)
        else UserContentRestoreResult.PartiallyRestored(result.restoredLexemeCount, skipped)
    }

    private fun now(): Long = System.currentTimeMillis()

    private class ExportBuilder {
        var note: String? = null
        var familiarity: String = Familiarity.UNKNOWN.storageKey
        var hidden: Boolean = false
        val tags = mutableListOf<String>()
        var meaningOverride: String? = null
    }
}
