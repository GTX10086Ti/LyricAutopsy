package com.lyricautopsy.app.grammar

import androidx.room.withTransaction
import com.lyricautopsy.app.data.GrammarPackDao
import com.lyricautopsy.app.data.LyricAutopsyDatabase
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
 * - [deletePack] is the one explicit removal of one version's pack (its lines
 *   and points go with it by cascade), and it clears that same version's hidden
 *   markers in the same user action so a re-import cannot inherit an orphaned
 *   hidden set.
 *
 * Both actions take the lyric version the caller captured (ticket 13). The
 * screen passes the version it is displaying instead of letting the action
 * re-resolve the Song's live active version, so a switch between rendering a
 * hint and tapping it cannot hide/delete another version's data.
 *
 * Editing an explanation in place is deliberately **not** here: that would need
 * a correction table of its own (a schema change this ticket may not make), so
 * the T15 "override" is the hide/restore marker the spec already provides.
 */
interface GrammarHintControlActions {
    /**
     * Hides or restores one hint, addressed by the pack's stable identities and
     * the captured [versionUuid] whose hints are on screen.
     *
     * [lineKey] and [pointKey] both come from the hint row that was tapped, so
     * the marker matches what the pack stored instead of being re-derived from
     * the text on screen.
     */
    suspend fun setHidden(
        trackId: Long,
        versionUuid: String,
        lineKey: String,
        pointKey: String,
        hidden: Boolean,
    )

    /**
     * Deletes exactly [versionUuid]'s Grammar Pack and its hidden markers; the
     * hint list becomes empty for that version only.
     */
    suspend fun deletePack(trackId: Long, versionUuid: String)
}

/**
 * Room-backed [GrammarHintControlActions].
 *
 * Every write goes through one existing seam: the pack delete is the pack DAO's
 * own statement, and every marker write is [UserContentRepository]'s, so the
 * override layer has a single writer (no second path into
 * `hidden_grammar_points` that could drift from export/restore). The target
 * version is the caller-captured [GrammarHintControlActions.setHidden] /
 * [GrammarHintControlActions.deletePack] argument and is verified to be owned
 * by the track before anything is written; the action never re-resolves the
 * live active version. A track whose external UUID cannot be resolved is a
 * broken navigation state rather than a normal one (the detail screen only
 * opens persisted songs), so both actions fail loudly *before* writing anything
 * instead of silently doing nothing — that keeps a failed control from looking
 * like it worked.
 *
 * [database] is optional so unit tests can use fake DAOs. When supplied (the
 * app always supplies it), the ownership check, the pack delete and the marker
 * clear run in one Room transaction, so deleting a pack can never leave
 * orphaned hidden markers if the second statement fails.
 */
class RoomGrammarHintControlActions(
    private val packDao: GrammarPackDao,
    private val userContentRepository: UserContentRepository,
    private val database: LyricAutopsyDatabase? = null,
) : GrammarHintControlActions {
    override suspend fun setHidden(
        trackId: Long,
        versionUuid: String,
        lineKey: String,
        pointKey: String,
        hidden: Boolean,
    ) {
        val trackExternalUuid = requireTrackExternalUuid(trackId)
        require(versionUuid.isNotBlank()) {
            "保存语法提示覆盖需要非空的歌词版本标识"
        }
        inTransaction {
            require(packDao.versionOwnedByTrackUuid(trackExternalUuid, versionUuid)) {
                "歌词版本 $versionUuid 不属于歌曲 $trackExternalUuid，无法保存语法提示覆盖"
            }
            // Only the named marker goes when restoring: the pack row that
            // carries the hint is untouched, and so is any other hidden hint of
            // the line or any other version's markers.
            userContentRepository.setGrammarPointHidden(
                trackExternalUuid = trackExternalUuid,
                versionUuid = versionUuid,
                lineKey = lineKey,
                pointKey = pointKey,
                hidden = hidden,
            )
        }
    }

    override suspend fun deletePack(trackId: Long, versionUuid: String) {
        val trackExternalUuid = requireTrackExternalUuid(trackId)
        require(versionUuid.isNotBlank()) {
            "删除语法提示需要非空的歌词版本标识"
        }
        inTransaction {
            require(packDao.versionOwnedByTrackUuid(trackExternalUuid, versionUuid)) {
                "歌词版本 $versionUuid 不属于歌曲 $trackExternalUuid，无法删除语法提示"
            }
            // One statement for the exact pair; the pack's lines and points are
            // removed by the existing cascade rather than by a point-by-point
            // delete.
            packDao.deletePackForVersion(trackExternalUuid, versionUuid)
            // Deleting the pack is the learner's explicit action, so that
            // version's override markers go with it. They live in a separate
            // table with no foreign key to the pack, so without this they would
            // be orphans and a re-import of the same version would silently
            // inherit the old hidden set. Other versions' markers and packs are
            // untouched.
            userContentRepository.clearHiddenGrammarPoints(trackExternalUuid, versionUuid)
        }
    }

    private suspend fun inTransaction(block: suspend () -> Unit) {
        val db = database
        if (db == null) {
            block()
        } else {
            db.withTransaction { block() }
        }
    }

    private suspend fun requireTrackExternalUuid(trackId: Long): String =
        requireNotNull(packDao.externalUuidForTrack(trackId)) {
            "歌曲 $trackId 缺少外部标识，无法保存语法提示覆盖"
        }
}
