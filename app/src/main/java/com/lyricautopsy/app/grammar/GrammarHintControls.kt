package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.GrammarPackDao
import com.lyricautopsy.app.usercontent.UserContentRepository

/**
 * The learner's control over a song's imported hints (T15).
 *
 * This is the **override layer**, not an editor of the source layer: the spec
 * keeps user corrections and hidden points beside generated/imported data
 * ("Allow user corrections to override displayed grammar ... without mutating
 * the original source layer"). Hiding a hint therefore writes one marker row in
 * `hidden_grammar_points` and leaves `grammar_packs` / `grammar_pack_lines` /
 * `grammar_pack_points` byte-for-byte as the import wrote them, so restoring the
 * hint needs no re-import and a re-imported pack inherits the same hidden set.
 *
 * Two actions exist, and each has exactly one writer:
 * - [setHidden] goes through [UserContentRepository.setGrammarPointHidden], the
 *   same single writer that restores, exports and imports the markers;
 * - [deletePack] is the one explicit removal of the song's pack (its lines and
 *   points go with it by cascade), and it clears the song's hidden markers in
 *   the same user action so a re-import cannot inherit an orphaned hidden set.
 *
 * Editing an explanation in place is deliberately **not** here: that would need
 * a correction table of its own (a schema change this ticket may not make), so
 * the T15 "override" is the hide/restore marker the spec already provides.
 */
interface GrammarHintControlActions {
    /**
     * Hides or restores one hint, addressed by the pack's stable identities.
     *
     * [lineKey] and [pointKey] both come from the hint row that was tapped, so
     * the marker matches what the pack stored instead of being re-derived from
     * the text on screen.
     */
    suspend fun setHidden(trackId: Long, lineKey: String, pointKey: String, hidden: Boolean)

    /** Deletes the song's whole Grammar Pack; the hint list becomes empty. */
    suspend fun deletePack(trackId: Long)
}

/**
 * Room-backed [GrammarHintControlActions].
 *
 * Every write goes through one existing seam: the pack delete is the pack DAO's
 * own statement, and every marker write is [UserContentRepository]'s, so the
 * override layer has a single writer (no second path into
 * `hidden_grammar_points` that could drift from export/restore). No schema
 * change, no query that could rewrite pack content, and no transaction that
 * spans the source and override layers. A track whose external UUID cannot be
 * resolved is a broken navigation state rather than a normal one (the detail
 * screen only opens persisted songs), so both actions fail loudly *before*
 * writing anything instead of silently doing nothing — that keeps a failed
 * control from looking like it worked.
 */
class RoomGrammarHintControlActions(
    private val packDao: GrammarPackDao,
    private val userContentRepository: UserContentRepository,
) : GrammarHintControlActions {
    override suspend fun setHidden(
        trackId: Long,
        lineKey: String,
        pointKey: String,
        hidden: Boolean,
    ) {
        val trackExternalUuid = requireTrackExternalUuid(trackId)
        // Only the named marker goes when restoring: the pack row that carries
        // the hint is untouched, and so is any other hidden hint of the line.
        userContentRepository.setGrammarPointHidden(trackExternalUuid, lineKey, pointKey, hidden)
    }

    override suspend fun deletePack(trackId: Long) {
        val trackExternalUuid = requireTrackExternalUuid(trackId)
        // One statement; the pack's lines and points are removed by the existing
        // cascade rather than by a point-by-point delete.
        packDao.deletePack(trackExternalUuid)
        // Deleting the whole pack is the learner's explicit action, so the
        // override markers go with it. They live in a separate table with no
        // foreign key to the pack, so without this they would be orphans and a
        // re-import of the same song would silently inherit the old hidden set.
        userContentRepository.clearHiddenGrammarPoints(trackExternalUuid)
    }

    private suspend fun requireTrackExternalUuid(trackId: Long): String =
        requireNotNull(packDao.externalUuidForTrack(trackId)) {
            "歌曲 $trackId 缺少外部标识，无法保存语法提示覆盖"
        }
}
