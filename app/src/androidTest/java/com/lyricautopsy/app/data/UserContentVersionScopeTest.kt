package com.lyricautopsy.app.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.usercontent.ExportedLexemeContent
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import com.lyricautopsy.app.usercontent.UserContentRestoreResult
import com.lyricautopsy.app.usercontent.UserContentTransferPreview
import com.lyricautopsy.app.usercontent.encodeUserContent
import com.lyricautopsy.app.usercontent.UserContentExportDocument
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 12 AC1/AC3 at the user-content seam.
 *
 * Display reads (hidden lexemes, track content rows, track tag rows) follow the
 * Song's active version only. Destructive per-Song transfer ownership keeps
 * reading **all versions of every Song** so a Lexeme shared through an inactive
 * version is never treated as private, exported or overwritten.
 */
@RunWith(AndroidJUnit4::class)
class UserContentVersionScopeTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var stateDao: TrackLyricStateDao
    private lateinit var versionDao: LyricVersionDao
    private lateinit var userContentDao: UserContentDao
    private lateinit var repository: UserContentRepository

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        lexemeDao = database.lexemeDao()
        stateDao = database.trackLyricStateDao()
        versionDao = database.lyricVersionDao()
        userContentDao = database.userContentDao()
        repository = UserContentRepositoryImpl(userContentDao, lexemeDao)
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun trackDisplayQueriesShowOnlyLexemesOfTheActiveVersion() = runBlocking {
        val song = seedSong("scope", listOf("alpha shared"), listOf("beta shared"))
        val lineA = lexemeDao.lyricLinesForVersion(song.trackId, song.versionA).single()
        val lineB = lexemeDao.lyricLinesForVersion(song.trackId, song.versionB).single()
        val alpha = seedOccurrence("alpha", "uuid-alpha", lineA)
        val shared = seedOccurrence("shared", "uuid-shared", lineA)
        seedOccurrence("shared", "uuid-shared", lineB)
        val beta = seedOccurrence("beta", "uuid-beta", lineB)

        content(alpha, note = "alpha note", hidden = true)
        content(beta, note = "beta note", hidden = true)
        content(shared, note = "shared note", hidden = false)
        userContentDao.attachTag(alpha, "alpha-tag", NOW)
        userContentDao.attachTag(beta, "beta-tag", NOW)
        userContentDao.attachTag(shared, "shared-tag", NOW)
        override(alpha, "alpha-meaning")
        override(beta, "beta-meaning")
        override(shared, "shared-meaning")

        // Version A is active: B-only beta is absent from every display read.
        assertEquals(setOf(alpha), repository.observeHiddenLexemeIds(song.trackId).first())
        val rowsA = repository.observeTrackUserContent(song.trackId).first()
        assertEquals(setOf(alpha, shared), rowsA.keys)
        assertEquals("alpha note", rowsA.getValue(alpha).note)
        assertEquals(listOf("alpha-tag"), rowsA.getValue(alpha).tags)
        assertEquals("alpha-meaning", rowsA.getValue(alpha).meaningOverride)
        assertTrue(rowsA.getValue(alpha).hidden)
        assertEquals("shared note", rowsA.getValue(shared).note)
        assertEquals(listOf("shared-tag"), rowsA.getValue(shared).tags)
        assertFalse(rowsA.getValue(shared).hidden)
        assertEquals(
            setOf(alpha to "alpha-tag", shared to "shared-tag"),
            userContentDao.observeTrackTagRows(song.trackId).first()
                .map { it.lexemeId to it.name }.toSet(),
        )
        assertEquals(
            setOf(alpha, shared),
            userContentDao.observeTrackContentRows(song.trackId, UserOverrideField.MEANING.storageKey)
                .first().map { it.lexemeId }.toSet(),
        )

        // Switch the Song's active version: display reads follow in the same order.
        assertEquals(1, stateDao.activate(song.trackId, song.versionA, song.versionB))
        assertEquals(setOf(beta), repository.observeHiddenLexemeIds(song.trackId).first())
        val rowsB = repository.observeTrackUserContent(song.trackId).first()
        assertEquals(setOf(beta, shared), rowsB.keys)
        assertEquals("beta note", rowsB.getValue(beta).note)
        assertEquals(listOf("beta-tag"), rowsB.getValue(beta).tags)
        assertEquals("beta-meaning", rowsB.getValue(beta).meaningOverride)
        assertFalse(rowsB.containsKey(alpha))
        assertEquals(
            setOf(beta to "beta-tag", shared to "shared-tag"),
            userContentDao.observeTrackTagRows(song.trackId).first()
                .map { it.lexemeId to it.name }.toSet(),
        )
        assertEquals(
            setOf(beta, shared),
            userContentDao.observeTrackContentRows(song.trackId, UserOverrideField.MEANING.storageKey)
                .first().map { it.lexemeId }.toSet(),
        )

        // Returning to A restores A's display rows exactly.
        assertEquals(1, stateDao.activate(song.trackId, song.versionB, song.versionA))
        assertEquals(setOf(alpha), repository.observeHiddenLexemeIds(song.trackId).first())
        assertEquals(setOf(alpha, shared), repository.observeTrackUserContent(song.trackId).first().keys)
    }

    @Test
    fun perSongTransferOwnershipAndRestoreReadAllVersionsOfEverySong() = runBlocking {
        val first = seedSong("first", listOf("private active"), listOf("private inactive"))
        val second = seedSong("second", listOf("second active"), listOf("second inactive"))
        val firstA = lexemeDao.lyricLinesForVersion(first.trackId, first.versionA).single()
        val firstB = lexemeDao.lyricLinesForVersion(first.trackId, first.versionB).single()
        val secondA = lexemeDao.lyricLinesForVersion(second.trackId, second.versionA).single()
        val secondB = lexemeDao.lyricLinesForVersion(second.trackId, second.versionB).single()

        val privActive = seedOccurrence("privActive", "uuid-priv-active", firstA)
        val sharedActiveBoth = seedOccurrence("sharedActiveBoth", "uuid-shared-active", firstA)
        seedOccurrence("sharedActiveBoth", "uuid-shared-active", secondA)
        // Shared only because the other Song's inactive version still owns it.
        val sharedOtherInactive = seedOccurrence("sharedOtherInactive", "uuid-shared-other", firstA)
        seedOccurrence("sharedOtherInactive", "uuid-shared-other", secondB)
        val privInactive = seedOccurrence("privInactive", "uuid-priv-inactive", firstB)
        // Shared only through inactive versions (one in each Song).
        val sharedOwnInactive = seedOccurrence("sharedOwnInactive", "uuid-shared-own", firstB)
        seedOccurrence("sharedOwnInactive", "uuid-shared-own", secondB)
        val secondPrivate = seedOccurrence("secondPrivate", "uuid-second-private", secondA)

        val all = listOf(
            privActive, sharedActiveBoth, sharedOtherInactive,
            privInactive, sharedOwnInactive, secondPrivate,
        )
        all.forEach { content(it, note = "note-$it", hidden = false) }
        // Keep non-transfer fields on a private lexeme to prove they are preserved.
        content(privActive, note = "note-$privActive", hidden = true, familiarity = Familiarity.LEARNING)
        userContentDao.attachTag(privInactive, "私有标签", NOW)
        userContentDao.attachTag(sharedOwnInactive, "共享标签", NOW)
        userContentDao.attachTag(sharedOtherInactive, "另一共享标签", NOW)
        override(privInactive, "私有纠正")
        override(sharedOwnInactive, "共享纠正")
        override(sharedOtherInactive, "另一共享纠正")

        // Ownership reads all versions: other-Song inactive ownership protects a
        // Lexeme for both Songs, and own inactive-only Lexemes still belong to S1.
        assertEquals(
            setOf(privActive, privInactive),
            userContentDao.privateLexemeIdsForTrack(first.trackId).toSet(),
        )
        assertEquals(
            setOf(secondPrivate),
            userContentDao.privateLexemeIdsForTrack(second.trackId).toSet(),
        )
        val shared = setOf(sharedActiveBoth, sharedOtherInactive, sharedOwnInactive)
        assertEquals(
            shared,
            userContentDao.sharedLexemesWithTransferableContent(first.trackId).toSet(),
        )
        assertEquals(
            shared,
            userContentDao.sharedLexemesWithTransferableContent(second.trackId).toSet(),
        )

        // Per-Song exports exclude every shared Lexeme, including those shared
        // only through inactive versions of either Song.
        assertEquals(
            setOf("uuid-priv-active", "uuid-priv-inactive"),
            userContentDao.exportContentRowsForTrack(first.trackId).map { it.externalUuid }.toSet(),
        )
        assertEquals(
            setOf("uuid-second-private"),
            userContentDao.exportContentRowsForTrack(second.trackId).map { it.externalUuid }.toSet(),
        )
        assertEquals(
            setOf("uuid-priv-inactive" to "私有标签"),
            userContentDao.exportTagRowsForTrack(first.trackId)
                .map { it.externalUuid to it.name }.toSet(),
        )
        assertEquals(
            setOf("uuid-priv-inactive"),
            userContentDao.exportOverrideRowsForTrack(first.trackId).map { it.externalUuid }.toSet(),
        )

        // Repository preview/export count only private content and report all
        // protected shared Lexemes, including the inactive-only ownership cases.
        assertEquals(
            UserContentTransferPreview(
                lexemeCount = 2,
                noteCount = 2,
                tagCount = 1,
                meaningCorrectionCount = 1,
                protectedSharedLexemeCount = 3,
                available = true,
            ),
            repository.previewTrackTransfer(first.trackId),
        )
        val exportedJson = repository.exportTrackJson(first.trackId, NOW)
        assertTrue(exportedJson.contains("uuid-priv-active"))
        assertTrue(exportedJson.contains("uuid-priv-inactive"))
        listOf("uuid-shared-active", "uuid-shared-other", "uuid-shared-own", "uuid-second-private")
            .forEach { uuid -> assertFalse("export leaked $uuid", exportedJson.contains(uuid)) }

        // A per-Song restore file naming all six Lexemes: S1 may only write its
        // two private ones. Shared notes/tags/overrides stay byte-for-byte intact,
        // even when S2 owns the shared occurrence only in its inactive version.
        val incoming = encodeUserContent(
            UserContentExportDocument(
                exportedAt = NOW + 1L,
                lexemes = listOf(
                    entry("uuid-priv-active", "new-$privActive"),
                    entry("uuid-priv-inactive", "new-$privInactive"),
                    entry("uuid-shared-active", "new-$sharedActiveBoth"),
                    entry("uuid-shared-other", "new-$sharedOtherInactive"),
                    entry("uuid-shared-own", "new-$sharedOwnInactive"),
                    entry("uuid-second-private", "new-$secondPrivate"),
                ),
            ),
        )
        val preview = repository.previewTrackRestore(first.trackId, incoming)
        assertTrue(preview.compatible)
        assertEquals(2, preview.lexemeCount)
        assertEquals(2, preview.noteCount)
        assertEquals(2, preview.tagCount)
        assertEquals(2, preview.meaningCorrectionCount)
        assertEquals(4, preview.skippedCount)

        val sharedBefore = sharedContents(
            sharedActiveBoth, sharedOtherInactive, sharedOwnInactive,
        )
        assertEquals(
            UserContentRestoreResult.PartiallyRestored(2, 4),
            repository.restoreTrackJson(first.trackId, incoming),
        )
        assertEquals("new-$privActive", repository.observeContent(privActive).first()!!.note)
        assertEquals("new-$privInactive", repository.observeContent(privInactive).first()!!.note)
        val privActiveContent = repository.observeContent(privActive).first()!!
        assertTrue("hidden flag must survive a per-Song restore", privActiveContent.hidden)
        assertEquals(Familiarity.LEARNING, privActiveContent.familiarity)
        assertEquals(
            setOf("fresh", "私有标签"),
            repository.observeTags(privInactive).first().toSet(),
        )
        assertEquals("新纠正", repository.observeOverride(privInactive, UserOverrideField.MEANING).first())
        assertEquals(sharedBefore, sharedContents(sharedActiveBoth, sharedOtherInactive, sharedOwnInactive))
        assertEquals("note-$secondPrivate", repository.observeContent(secondPrivate).first()!!.note)
        assertEquals(
            "shared note must be untouched",
            "note-$sharedOtherInactive",
            repository.observeContent(sharedOtherInactive).first()!!.note,
        )
        assertEquals(
            setOf("共享标签"),
            repository.observeTags(sharedOwnInactive).first().toSet(),
        )
        assertEquals(
            "共享纠正",
            repository.observeOverride(sharedOwnInactive, UserOverrideField.MEANING).first(),
        )
        assertEquals(
            "另一共享纠正",
            repository.observeOverride(sharedOtherInactive, UserOverrideField.MEANING).first(),
        )

        // S2's own transfer sees S2Private only; shared lexemes are protected
        // through S1's active occurrence even though S2 owns an inactive one.
        assertEquals(
            UserContentRestoreResult.PartiallyRestored(1, 5),
            repository.restoreTrackJson(second.trackId, incoming),
        )
        assertEquals(
            "shared note must stay as it was",
            "note-$sharedOtherInactive",
            repository.observeContent(sharedOtherInactive).first()!!.note,
        )
        assertEquals("note-$sharedActiveBoth", repository.observeContent(sharedActiveBoth).first()!!.note)
        assertEquals("note-$sharedOwnInactive", repository.observeContent(sharedOwnInactive).first()!!.note)
        assertEquals(
            "S1's private note must be untouched by S2",
            "new-$privActive",
            repository.observeContent(privActive).first()!!.note,
        )
    }

    // --- fixtures -----------------------------------------------------------

    private data class SongFixture(
        val trackId: Long,
        val versionA: String,
        val versionB: String,
    )

    private suspend fun seedSong(
        prefix: String,
        linesA: List<String>,
        linesB: List<String>,
    ): SongFixture {
        val stamp = System.nanoTime()
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "$prefix-song-$stamp",
                title = "Song $prefix",
                artist = null,
                durationMs = 20_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "$prefix-fingerprint-$stamp",
                createdAt = NOW,
            ),
        )
        val versionA = requireNotNull(stateDao.activeVersionUuid(trackId))
        trackDao.insertLyricLinesForVersion(
            trackId,
            versionA,
            linesA.mapIndexed { index, text ->
                line(trackId, "a-$prefix-$index", index + 1, text, start = 1_000L * (index + 1))
            },
        )
        val versionB = versionDao.createVersion(
            trackId = trackId,
            displayName = "Version B $prefix",
            fileName = "b.lrc",
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = 2_000L,
        ).versionUuid
        trackDao.insertLyricLinesForVersion(
            trackId,
            versionB,
            linesB.mapIndexed { index, text ->
                line(trackId, "b-$prefix-$index", index + 1, text, start = 2_000L * (index + 1))
            },
        )
        return SongFixture(trackId, versionA, versionB)
    }

    private fun line(
        trackId: Long,
        lineKey: String,
        order: Int,
        text: String,
        start: Long,
    ) = LyricLineEntity(
        trackId = trackId,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = text,
        startTimeMs = start,
        endTimeMs = start + 1_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = lineKey,
    )

    private suspend fun seedOccurrence(
        form: String,
        uuid: String,
        line: LyricLineEntity,
    ): Long {
        val existing = lexemeDao.findLexeme("en", form)
        val id = existing?.lexemeId ?: run {
            lexemeDao.insertLexeme(
                LexemeEntity(
                    externalUuid = uuid,
                    language = "en",
                    normalizedForm = form,
                    displayForm = form,
                    partOfSpeech = "verb",
                    ipa = null,
                    reading = null,
                    baseMeaning = "释义 $form",
                    meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = NOW,
                ),
            )
            requireNotNull(lexemeDao.findLexeme("en", form)).lexemeId
        }
        lexemeDao.insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = id,
                    lyricLineId = line.lyricLineId,
                    language = "en",
                    surface = form,
                    utf16Start = 0,
                    utf16End = form.length,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = NOW,
                ),
            ),
        )
        return id
    }

    private suspend fun content(
        lexemeId: Long,
        note: String,
        hidden: Boolean,
        familiarity: Familiarity = Familiarity.UNKNOWN,
    ) {
        userContentDao.upsertContent(
            UserLexemeContentEntity(
                lexemeId = lexemeId,
                note = note,
                familiarity = familiarity.storageKey,
                hidden = hidden,
                updatedAt = NOW,
            ),
        )
    }

    private suspend fun override(lexemeId: Long, value: String) {
        userContentDao.upsertOverride(
            UserOverrideEntity(
                lexemeId = lexemeId,
                field = UserOverrideField.MEANING.storageKey,
                value = value,
                updatedAt = NOW,
            ),
        )
    }

    private fun entry(uuid: String, note: String) = ExportedLexemeContent(
        externalUuid = uuid,
        note = note,
        tags = listOf("fresh"),
        meaningOverride = "新纠正",
    )

    private suspend fun sharedContents(vararg ids: Long): List<Triple<Long, String?, List<String>>> =
        ids.map { id ->
            Triple(
                id,
                repository.observeContent(id).first()?.note,
                repository.observeTags(id).first(),
            )
        }

    private companion object {
        const val NOW = 1_700_000_000_000L
    }
}
