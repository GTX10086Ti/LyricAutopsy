package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.GrammarHintRow
import com.lyricautopsy.app.data.GrammarPackDao
import com.lyricautopsy.app.data.GrammarPackEntity
import com.lyricautopsy.app.data.GrammarPackLineEntity
import com.lyricautopsy.app.data.GrammarPackPointEntity
import com.lyricautopsy.app.data.StoredGrammarPointRow
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.usercontent.ExportedHiddenGrammarPoint
import com.lyricautopsy.app.usercontent.LexemeUserContent
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRestoreResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T15 AC4/AC5 at the control layer: hiding a hint must be an override-layer
 * write through the repository's single writer, and deleting a pack must be the
 * one explicit source-layer write — followed by clearing that song's markers.
 *
 * The pack DAO is a fake that **records every write** instead of touching a
 * database, so "the pack tables were not written" is asserted directly (an empty
 * write log) rather than inferred from a missing side effect. The user layer is
 * a fake [UserContentRepository]: the controller must not reach the DAO at all,
 * because exporting, restoring and hiding have to agree on one writer. A read
 * either fake has no business serving throws, so an accidental extra query fails
 * the test too. The real Room behaviour — pack rows byte-for-byte identical,
 * markers really deleted with the pack — is pinned on a device database in
 * `androidTest/.../GrammarHintControlsTest.kt`.
 */
class GrammarHintControlsTest {
    private val packDao = RecordingPackDao(externalUuid = TRACK_UUID)
    private val userContent = RecordingUserContentRepository()
    private val actions = RoomGrammarHintControlActions(
        packDao = packDao,
        userContentRepository = userContent,
    )

    @Test
    fun hidingAPointGoesThroughTheRepositoryAndWritesNoPackRow() = runBlocking {
        actions.setHidden(
            trackId = TRACK_ID,
            versionUuid = TRACK_VERSION,
            lineKey = LINE_KEY,
            pointKey = POINT_KEY,
            hidden = true,
        )

        // AC4: the source layer saw no write at all, not even a no-op update.
        assertEquals(emptyList<String>(), packDao.writes)
        // One writer for the marker: the repository, exactly once, with the
        // pack's stable identities and the captured active version, never
        // anything re-derived on screen.
        assertEquals(
            listOf(HiddenCall(TRACK_UUID, TRACK_VERSION, LINE_KEY, POINT_KEY, hidden = true)),
            userContent.hiddenCalls,
        )
        // Hiding is not deleting, so no version's markers were cleared.
        assertEquals(emptyList<Pair<String, String>>(), userContent.clearedVersions)
    }

    @Test
    fun restoringAPointAsksTheRepositoryForExactlyThatMarker() = runBlocking {
        actions.setHidden(
            trackId = TRACK_ID,
            versionUuid = TRACK_VERSION,
            lineKey = LINE_KEY,
            pointKey = POINT_KEY,
            hidden = false,
        )

        assertEquals(emptyList<String>(), packDao.writes)
        assertEquals(
            listOf(HiddenCall(TRACK_UUID, TRACK_VERSION, LINE_KEY, POINT_KEY, hidden = false)),
            userContent.hiddenCalls,
        )
        assertEquals(emptyList<Pair<String, String>>(), userContent.clearedVersions)
    }

    @Test
    fun deletingThePackIsOneStatementPlusOneMarkerClear() = runBlocking {
        actions.deletePack(TRACK_ID, TRACK_VERSION)

        // AC5/source layer: exactly this version's pack row is removed once, and
        // its lines/points go with it by cascade — never a per-line/per-point
        // delete here and never another version's pack.
        assertEquals(listOf("deletePackForVersion"), packDao.writes)
        assertEquals(listOf(TRACK_UUID to TRACK_VERSION), packDao.deletedPacks)
        // The markers are a separate table with no FK: an explicit delete must
        // clear this exact version's hidden set too, or a re-import inherits it.
        assertEquals(listOf(TRACK_UUID to TRACK_VERSION), userContent.clearedVersions)
        assertEquals(emptyList<HiddenCall>(), userContent.hiddenCalls)
    }

    @Test
    fun aTrackWithoutExternalUuidFailsBeforeWritingAnything() = runBlocking {
        packDao.externalUuid = null

        val hide = runCatching {
            actions.setHidden(TRACK_ID, TRACK_VERSION, LINE_KEY, POINT_KEY, hidden = true)
        }.exceptionOrNull()
        val delete = runCatching { actions.deletePack(TRACK_ID, TRACK_VERSION) }.exceptionOrNull()

        // A song the pack layer cannot identify is a broken navigation state, so
        // both actions refuse it loudly instead of silently doing nothing.
        assertTrue(
            "setHidden should refuse an unidentified track, got $hide",
            hide is IllegalArgumentException,
        )
        assertTrue(
            "deletePack should refuse an unidentified track, got $delete",
            delete is IllegalArgumentException,
        )
        assertEquals(emptyList<String>(), packDao.writes)
        assertEquals(emptyList<HiddenCall>(), userContent.hiddenCalls)
        assertEquals(emptyList<Pair<String, String>>(), userContent.clearedVersions)
    }

    @Test
    fun aVersionNotOwnedByTheSongIsRejectedBeforeWritingAnything() = runBlocking {
        val staleVersion = "cccccccc-1111-2222-3333-444444444444"

        val hide = runCatching {
            actions.setHidden(TRACK_ID, staleVersion, LINE_KEY, POINT_KEY, hidden = true)
        }.exceptionOrNull()
        val delete = runCatching { actions.deletePack(TRACK_ID, staleVersion) }.exceptionOrNull()

        assertTrue(
            "setHidden should refuse a version the Song does not own, got $hide",
            hide is IllegalArgumentException,
        )
        assertTrue(
            "deletePack should refuse a version the Song does not own, got $delete",
            delete is IllegalArgumentException,
        )
        assertEquals(emptyList<String>(), packDao.writes)
        assertEquals(emptyList<HiddenCall>(), userContent.hiddenCalls)
        assertEquals(emptyList<Pair<String, String>>(), userContent.clearedVersions)
    }

    @Test
    fun aBlankCapturedVersionIsRejectedBeforeWritingAnything() = runBlocking {
        val hide = runCatching {
            actions.setHidden(TRACK_ID, "   ", LINE_KEY, POINT_KEY, hidden = true)
        }.exceptionOrNull()
        val delete = runCatching { actions.deletePack(TRACK_ID, "   ") }.exceptionOrNull()

        assertTrue("setHidden should refuse a blank version, got $hide", hide is IllegalArgumentException)
        assertTrue("deletePack should refuse a blank version, got $delete", delete is IllegalArgumentException)
        assertEquals(emptyList<String>(), packDao.writes)
        assertEquals(emptyList<HiddenCall>(), userContent.hiddenCalls)
        assertEquals(emptyList<Pair<String, String>>(), userContent.clearedVersions)
    }

    private companion object {
        const val TRACK_ID = 7L
        const val TRACK_UUID = "aaaaaaaa-1111-2222-3333-444444444444"
        const val TRACK_VERSION = "bbbbbbbb-1111-2222-3333-444444444444"
        const val LINE_KEY = "en|Hello world|1"
        const val POINT_KEY = "en|Hello world|1#tense#Hello#1"
    }
}

private const val HINT_VERSION = "bbbbbbbb-1111-2222-3333-444444444444"

/** One hide/restore as the controller asked the repository for it. */
private data class HiddenCall(
    val trackExternalUuid: String,
    val versionUuid: String,
    val lineKey: String,
    val pointKey: String,
    val hidden: Boolean,
)

/**
 * A [GrammarPackDao] that records the writes T15 could cause and refuses every
 * read it has no business making.
 *
 * The write log is the AC4 evidence: an empty log means the source layer was not
 * touched, whatever the fake was asked to do.
 */
private class RecordingPackDao(
    var externalUuid: String?,
    var activeVersion: String? = HINT_VERSION,
) : GrammarPackDao {
    val writes = mutableListOf<String>()
    val deletedPacks = mutableListOf<Pair<String, String>>()
    var ownedVersions: Set<String> = setOf(HINT_VERSION)

    override suspend fun externalUuidForTrack(trackId: Long): String? = externalUuid

    override suspend fun activeVersionUuidForTrack(trackId: Long): String? = activeVersion

    override suspend fun activeVersionUuidForTrackExternal(trackExternalUuid: String): String? = activeVersion

    override suspend fun versionExistsForTrack(trackId: Long, versionUuid: String): Boolean = false

    override suspend fun versionOwnedByTrackUuid(
        trackExternalUuid: String,
        versionUuid: String,
    ): Boolean = trackExternalUuid == externalUuid && versionUuid in ownedVersions

    override suspend fun insertPack(pack: GrammarPackEntity): Long = record("insertPack")

    override suspend fun insertLine(line: GrammarPackLineEntity): Long = record("insertLine")

    override suspend fun insertPoint(point: GrammarPackPointEntity): Long = record("insertPoint")

    override suspend fun deletePackForVersion(trackExternalUuid: String, versionUuid: String) {
        writes += "deletePackForVersion"
        deletedPacks += trackExternalUuid to versionUuid
    }

    override suspend fun deleteLine(packId: Long, lineKey: String) = Unit.also {
        writes += "deleteLine"
    }

    override suspend fun updatePackMetadataForVersion(
        trackExternalUuid: String,
        versionUuid: String,
        schemaVersion: Int,
        source: String,
        model: String?,
        promptVersion: String?,
        explanationLanguage: String?,
        lyricsFingerprint: String,
        trackFingerprint: String,
        primaryLanguage: String?,
        batchIndex: Int?,
        batchTotal: Int?,
        packGeneratedAt: Long?,
        importedAt: Long,
    ) = Unit.also { writes += "updatePackMetadataForVersion" }

    override fun observePack(trackExternalUuid: String): Flow<GrammarPackEntity?> =
        refuse("observePack")

    override fun observePackForVersion(
        trackExternalUuid: String,
        versionUuid: String,
    ): Flow<GrammarPackEntity?> = refuse("observePackForVersion")

    override fun observeLines(packId: Long): Flow<List<GrammarPackLineEntity>> =
        refuse("observeLines")

    override fun observePoints(lineId: Long): Flow<List<GrammarPackPointEntity>> =
        refuse("observePoints")

    override fun observeCoveredLineKeys(packId: Long): Flow<List<String>> =
        refuse("observeCoveredLineKeys")

    override fun observeHintsForTrack(trackId: Long): Flow<List<GrammarHintRow>> =
        refuse("observeHintsForTrack")

    override suspend fun pointsForTrack(trackId: Long): List<StoredGrammarPointRow> =
        refuse("pointsForTrack")

    override suspend fun pointsForTrackVersion(
        trackId: Long,
        versionUuid: String,
    ): List<StoredGrammarPointRow> = refuse("pointsForTrackVersion")

    override suspend fun packIdForVersion(trackExternalUuid: String, versionUuid: String): Long? =
        refuse("packIdForVersion")

    private fun record(name: String): Long {
        writes += name
        return 0L
    }
}

/**
 * A [UserContentRepository] that records the two grammar-marker calls and
 * refuses every other member — a hint control that wrote user content, tags or
 * overrides, or that reached the DAO behind the repository, would fail here
 * rather than pass unnoticed.
 */
private class RecordingUserContentRepository : UserContentRepository {
    val hiddenCalls = mutableListOf<HiddenCall>()
    val clearedVersions = mutableListOf<Pair<String, String>>()

    override suspend fun setGrammarPointHidden(
        trackExternalUuid: String,
        versionUuid: String,
        lineKey: String,
        pointKey: String,
        hidden: Boolean,
    ) {
        hiddenCalls += HiddenCall(trackExternalUuid, versionUuid, lineKey, pointKey, hidden)
    }

    override suspend fun clearHiddenGrammarPoints(trackExternalUuid: String, versionUuid: String) {
        clearedVersions += trackExternalUuid to versionUuid
    }

    override fun observeContent(lexemeId: Long): Flow<LexemeUserContent?> = refuse("observeContent")

    override fun observeTags(lexemeId: Long): Flow<List<String>> = refuse("observeTags")

    override fun observeOverride(lexemeId: Long, field: UserOverrideField): Flow<String?> =
        refuse("observeOverride")

    override fun observeHiddenLexemeIds(trackId: Long): Flow<Set<Long>> =
        refuse("observeHiddenLexemeIds")

    override fun observeTrackUserContent(trackId: Long): Flow<Map<Long, LexemeUserContent>> =
        refuse("observeTrackUserContent")

    override suspend fun setNote(lexemeId: Long, note: String?) = refuse("setNote")

    override suspend fun setFamiliarity(lexemeId: Long, familiarity: Familiarity) =
        refuse("setFamiliarity")

    override suspend fun setHidden(lexemeId: Long, hidden: Boolean) = refuse("setHidden")

    override suspend fun addTag(lexemeId: Long, name: String) = refuse("addTag")

    override suspend fun removeTag(lexemeId: Long, name: String) = refuse("removeTag")

    override suspend fun setOverride(
        lexemeId: Long,
        field: UserOverrideField,
        value: String?,
    ) = refuse("setOverride")

    override suspend fun clearOverride(lexemeId: Long, field: UserOverrideField) =
        refuse("clearOverride")

    override suspend fun hiddenGrammarPoints(): List<ExportedHiddenGrammarPoint> =
        refuse("hiddenGrammarPoints")

    override suspend fun exportJson(exportedAt: Long): String = refuse("exportJson")

    override suspend fun restoreJson(text: String): UserContentRestoreResult =
        refuse("restoreJson")
}

/**
 * Fails the calling test: the hint control must not reach this member. Generic so
 * it can stand in for a `Flow`, a collection, a row or `Unit`.
 */
private fun refuse(member: String): Nothing =
    throw UnsupportedOperationException("语法提示控制不应调用 $member")
