package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.GrammarPackDao
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineValidityState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

/**
 * Assembles the [GrammarPackStateInput] for one track and derives its
 * [GrammarPackState] (T14.10).
 *
 * Kept out of the composables: a screen receives a `Flow<GrammarPackState>` and
 * only renders it, so no screen ever queries the database during recomposition,
 * and every screen that shows the state (detail card, library badge) gets the
 * same answer from the same derivation.
 */
interface GrammarPackStateSource {
    /** Emits again whenever the pack, its lines/points or the lyrics change. */
    fun observeState(trackId: Long): Flow<GrammarPackState>
}

/**
 * Room-backed [GrammarPackStateSource].
 *
 * The flow is a `flatMapLatest` over the track's external UUID (resolved once,
 * because a pack is keyed by that stable identity), then over the pack row:
 *
 * - no UUID or no pack → a constant [GrammarPackState.NONE], without touching
 *   the line tables, so an un-imported song costs one query;
 * - with a pack → one `combine` of [GrammarPackDao.observeCoveredLineKeys] (a
 *   single JOIN, no N+1) and the current lyric lines. Room invalidates each
 *   query on writes to its own tables, so any of pack metadata, points or lyrics
 *   changing re-derives the state.
 *
 * The lyrics side is [LyricLineDataSource.observeLyricLines], the same seam the
 * detail screen already reads; the fingerprint is computed with
 * [lyricsFingerprintOf], the identical mapping export and import verification
 * use, so the "changed lyrics" decision can never disagree with the import.
 *
 * `distinctUntilChanged` keeps an unchanged state from recomposing the badge on
 * unrelated writes.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RoomGrammarPackStateSource(
    private val packDao: GrammarPackDao,
    private val lyricLineDataSource: LyricLineDataSource,
) : GrammarPackStateSource {
    override fun observeState(trackId: Long): Flow<GrammarPackState> =
        flow { emit(packDao.externalUuidForTrack(trackId)) }
            .flatMapLatest { externalUuid ->
                if (externalUuid == null) {
                    flowOf(GrammarPackState.NONE)
                } else {
                    observePackState(trackId, externalUuid)
                }
            }
            .distinctUntilChanged()

    private fun observePackState(
        trackId: Long,
        externalUuid: String,
    ): Flow<GrammarPackState> =
        packDao.observePack(externalUuid).flatMapLatest { pack ->
            if (pack == null) {
                flowOf(GrammarPackState.NONE)
            } else {
                combine(
                    packDao.observeCoveredLineKeys(pack.id),
                    lyricLineDataSource.observeLyricLines(trackId),
                ) { coveredLineKeys, lines ->
                    deriveGrammarPackState(
                        GrammarPackStateInput(
                            pack = pack,
                            // The fingerprint deliberately covers *every* line:
                            // the exported pack was fingerprinted over all of
                            // them, so filtering here would make a matching pack
                            // look STALE. Coverage below is the opposite case —
                            // see the asymmetry note on [deriveGrammarPackState].
                            currentLyricsFingerprint = lyricsFingerprintOf(lines),
                            currentLineKeys = lines
                                .filter { it.validityState != LyricLineValidityState.INVALID_TIMING.storageKey }
                                .map { it.lineKey }
                                .toSet(),
                            coveredLineKeys = coveredLineKeys.toSet(),
                        ),
                    )
                }
            }
        }
}
