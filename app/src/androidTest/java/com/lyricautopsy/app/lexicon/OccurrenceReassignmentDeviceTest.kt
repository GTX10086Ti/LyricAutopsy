package com.lyricautopsy.app.lexicon

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LanguagePackRepositoryImpl
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_SONG
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.ReviewEventEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.library.LexemeCreationOutcome
import com.lyricautopsy.app.library.NewLexemeDraft
import com.lyricautopsy.app.library.RoomLexemeLibraryRepository
import com.lyricautopsy.app.review.ReviewRating
import com.lyricautopsy.app.review.observeReviewUserContent
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 08 · Stories 5, 31–33 · Check 22 · Database "Occurrence identity and
 * deletion" / "Recognition and edits".
 *
 * Real Room v16 repository contract: preview the exact second occurrence of two
 * 生 repetitions (supplementary-character line included), reassign it in place
 * without touching identity, range, clip, other repetition or histories, create
 * a new same-headword peer, reject stale/legacy previews without writing, and
 * transfer the recognition default separately so only future/new spans change.
 */
@RunWith(AndroidJUnit4::class)
class OccurrenceReassignmentDeviceTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var lexemeDao: LexemeDao
    private lateinit var reassignment: RoomOccurrenceReassignmentRepository
    private lateinit var library: RoomLexemeLibraryRepository
    private var uuidCounter = 0

    @Before
    fun openDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        lexemeDao = database.lexemeDao()
        reassignment = RoomOccurrenceReassignmentRepository(database)
        uuidCounter = 0
        library = RoomLexemeLibraryRepository(
            database = database,
            now = { 1_000L + uuidCounter },
            newExternalUuid = {
                uuidCounter++
                "t08-uuid-$uuidCounter"
            },
        )
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun previewTargetsExactSecondOccurrenceWithSupplementaryLineAndEligiblePeers() = runBlocking {
        val fixture = seedFixture()
        val before = snapshot(fixture)
        val outcome = reassignment.preview(
            fixture.trackId,
            fixture.versionUuid,
            fixture.secondOccurrenceId,
        ) as OccurrenceReassignmentPreviewOutcome.Ready
        val preview = outcome.preview

        // Supplementary emoji occupies two UTF-16 code units: 生 sits at [2,3) and [7,8).
        assertEquals("😀生の音に、生を感じる", fixture.line.normalizedText)
        assertEquals(2, fixture.firstStart)
        assertEquals(3, fixture.firstEnd)
        assertEquals(7, fixture.secondStart)
        assertEquals(8, fixture.secondEnd)
        assertEquals(
            fixture.line.normalizedText.substring(fixture.secondStart, fixture.secondEnd),
            preview.position.surface,
        )
        assertEquals(fixture.trackId, preview.position.trackId)
        assertEquals(fixture.versionUuid, preview.position.versionUuid)
        assertEquals(fixture.line.lyricLineId, preview.position.lyricLineId)
        assertEquals(fixture.line.lineKey, preview.position.lineKey)
        assertEquals(7, preview.position.utf16Start)
        assertEquals(8, preview.position.utf16End)
        assertEquals("生", preview.position.surface)
        assertEquals(fixture.secondOccurrenceId, preview.occurrenceId)
        assertEquals("夕暮れの駅", preview.songTitle)
        assertEquals(fixture.line.normalizedText, preview.lineText)
        assertEquals("ja", preview.language)
        assertEquals("生", preview.normalizedForm)
        assertEquals(fixture.first.lexemeId, preview.current.lexemeId)
        assertEquals("なま", preview.current.effectiveReading)
        assertFalse(preview.manuallyAssigned)
        assertEquals(fixture.first.lexemeId, preview.currentDefaultLexemeId)
        assertEquals(fixture.first.externalUuid, preview.currentDefaultExternalUuid)

        // Only same-language, same-headword peers are offered, excluding the current lexeme.
        assertEquals(
            listOf(fixture.thirdPeer.lexemeId, fixture.peer.lexemeId),
            preview.peers.map { it.lexemeId },
        )
        assertEquals(listOf("しょう", "せい"), preview.peers.map { it.effectiveReading })
        assertTrue(preview.peers.none { it.lexemeId == fixture.first.lexemeId })
        assertTrue(preview.peers.none { it.lexemeId == fixture.englishLexemeId })
        assertTrue(preview.peers.none { it.lexemeId == fixture.otherHeadLexemeId })

        // Both 生 positions in the line are separate targets with their own offsets.
        assertEquals(
            listOf(
                Triple(fixture.firstOccurrenceId, 2, 3),
                Triple(fixture.secondOccurrenceId, 7, 8),
            ),
            preview.occurrenceTargets.map { Triple(it.occurrenceId, it.utf16Start, it.utf16End) },
        )
        assertEquals(listOf("生", "生"), preview.occurrenceTargets.map { it.surface })
        assertEquals(listOf("なま", "なま"), preview.occurrenceTargets.map { it.currentReading })

        // Previewing the first occurrence resolves its own range independently.
        val firstPreview = (
            reassignment.preview(fixture.trackId, fixture.versionUuid, fixture.firstOccurrenceId)
                as OccurrenceReassignmentPreviewOutcome.Ready
            ).preview
        assertEquals(fixture.firstOccurrenceId, firstPreview.occurrenceId)
        assertEquals(2, firstPreview.position.utf16Start)
        assertEquals(3, firstPreview.position.utf16End)
        assertEquals(listOf(fixture.thirdPeer.lexemeId, fixture.peer.lexemeId), firstPreview.peers.map { it.lexemeId })

        // Preview is read-only: nothing changed in any table.
        assertEquals(before, snapshot(fixture))
    }

    @Test
    fun applySecondReassignmentInPlacePreservesIdentityClipOtherRepetitionAndHistories() = runBlocking {
        val fixture = seedFixture()
        val userContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
        userContent.setNote(fixture.first.lexemeId, "第一处笔记")
        database.studyScopeDao().upsertPreference(fixture.first.lexemeId, "FORCE")
        database.studyScopeDao().upsertPreference(fixture.peer.lexemeId, "IGNORE")
        val beforeOccurrences = lexemeDao.occurrences()
        val firstBefore = beforeOccurrences.single { it.occurrenceId == fixture.firstOccurrenceId }
        val secondBefore = beforeOccurrences.single { it.occurrenceId == fixture.secondOccurrenceId }
        val lexemesBefore = lexemeDao.lexemes()
        val clipBefore = database.practiceClipDao().clipsForTrack(fixture.trackId).single()
        val eventsBefore = database.reviewEventDao().events()
        val statesBefore = database.reviewStateDao().states()
        val preferencesBefore = preferences()

        val preview = (
            reassignment.preview(fixture.trackId, fixture.versionUuid, fixture.secondOccurrenceId)
                as OccurrenceReassignmentPreviewOutcome.Ready
            ).preview
        val applied = reassignment.apply(preview, fixture.peer.lexemeId)
        assertEquals(
            OccurrenceReassignmentApplyOutcome.Applied(fixture.secondOccurrenceId, fixture.peer.lexemeId),
            applied,
        )

        val afterOccurrences = lexemeDao.occurrences()
        val firstAfter = afterOccurrences.single { it.occurrenceId == fixture.firstOccurrenceId }
        val secondAfter = afterOccurrences.single { it.occurrenceId == fixture.secondOccurrenceId }
        // Only the second occurrence changed: ID, range, surface, line, language and time stay.
        assertEquals(secondBefore.copy(lexemeId = fixture.peer.lexemeId, manuallyAssigned = true, contextualMeaning = null, provenance = null), secondAfter)
        assertEquals(fixture.secondOccurrenceId, secondAfter.occurrenceId)
        assertEquals(7, secondAfter.utf16Start)
        assertEquals(8, secondAfter.utf16End)
        assertEquals("生", secondAfter.surface)
        assertEquals(fixture.line.lyricLineId, secondAfter.lyricLineId)
        assertEquals(secondBefore.createdAt, secondAfter.createdAt)
        assertTrue(secondAfter.manuallyAssigned)
        assertNull(secondAfter.contextualMeaning)
        assertNull(secondAfter.provenance)
        // The first repetition is untouched.
        assertEquals(firstBefore, firstAfter)
        assertEquals(fixture.first.lexemeId, firstAfter.lexemeId)
        assertFalse(firstAfter.manuallyAssigned)
        assertEquals("生的；未经加工的", firstAfter.contextualMeaning)

        // Clip keeps its exact occurrence pointer and range.
        val clipAfter = database.practiceClipDao().clipsForTrack(fixture.trackId).single()
        assertEquals(clipBefore, clipAfter)
        assertEquals(fixture.secondOccurrenceId, clipAfter.occurrenceId)
        assertEquals(1200L, clipAfter.startMs)
        assertEquals(2400L, clipAfter.endMs)

        // Lexeme rows, markers, histories, preferences and notes are unchanged.
        assertEquals(lexemesBefore, lexemeDao.lexemes())
        assertEquals(1, lexemeDao.lexemeById(fixture.first.lexemeId)?.recognitionDefault)
        assertNull(lexemeDao.lexemeById(fixture.peer.lexemeId)?.recognitionDefault)
        assertTrue(lexemeDao.recognitionDefaultViolations().isEmpty())
        assertEquals(eventsBefore, database.reviewEventDao().events())
        assertEquals(statesBefore, database.reviewStateDao().states())
        assertEquals(preferencesBefore, preferences())
        assertEquals("第一处笔记", userContent.noteFor(fixture.first.lexemeId))
        assertNull(userContent.noteFor(fixture.peer.lexemeId))

        // A fresh preview of the same occurrence now shows the peer as current and
        // offers the original lexeme back, never silently choosing one.
        val refreshed = (
            reassignment.preview(fixture.trackId, fixture.versionUuid, fixture.secondOccurrenceId)
                as OccurrenceReassignmentPreviewOutcome.Ready
            ).preview
        assertEquals(fixture.peer.lexemeId, refreshed.current.lexemeId)
        assertTrue(refreshed.manuallyAssigned)
        assertTrue(refreshed.peers.any { it.lexemeId == fixture.first.lexemeId })
        assertTrue(refreshed.peers.none { it.lexemeId == fixture.peer.lexemeId })
        assertEquals(fixture.secondOccurrenceId, refreshed.occurrenceId)
    }

    @Test
    fun reassignmentClearsDictionaryGlossButPreservesIndependentContextualContent() = runBlocking {
        val fixture = seedFixture()
        // Make the second occurrence carry an independent contextual sense.
        database.openHelper.writableDatabase.execSQL(
            "UPDATE occurrences SET contextualMeaning = '此句语境义', provenance = 'GENERATED' " +
                "WHERE id = ${fixture.secondOccurrenceId}",
        )
        val secondPreview = (
            reassignment.preview(fixture.trackId, fixture.versionUuid, fixture.secondOccurrenceId)
                as OccurrenceReassignmentPreviewOutcome.Ready
            ).preview
        assertTrue(reassignment.apply(secondPreview, fixture.peer.lexemeId) is OccurrenceReassignmentApplyOutcome.Applied)
        val preserved = lexemeDao.occurrences().single { it.occurrenceId == fixture.secondOccurrenceId }
        assertEquals("此句语境义", preserved.contextualMeaning)
        assertEquals("GENERATED", preserved.provenance)
        assertEquals(fixture.peer.lexemeId, preserved.lexemeId)

        // The first occurrence still holds a DICTIONARY gloss; reassigning clears it.
        val firstPreview = (
            reassignment.preview(fixture.trackId, fixture.versionUuid, fixture.firstOccurrenceId)
                as OccurrenceReassignmentPreviewOutcome.Ready
            ).preview
        assertTrue(reassignment.apply(firstPreview, fixture.peer.lexemeId) is OccurrenceReassignmentApplyOutcome.Applied)
        val cleared = lexemeDao.occurrences().single { it.occurrenceId == fixture.firstOccurrenceId }
        assertEquals(fixture.peer.lexemeId, cleared.lexemeId)
        assertTrue(cleared.manuallyAssigned)
        assertNull(cleared.contextualMeaning)
        assertNull(cleared.provenance)
        // The original lexeme's own base gloss is untouched.
        assertEquals("生的；未经加工的", lexemeDao.lexemeById(fixture.first.lexemeId)?.baseMeaning)
    }

    @Test
    fun createNewPeerPathUsesFreshIdentityNullMarkerAndIsImmediatelyEligible() = runBlocking {
        val fixture = seedFixture()
        val preview = (
            reassignment.preview(fixture.trackId, fixture.versionUuid, fixture.secondOccurrenceId)
                as OccurrenceReassignmentPreviewOutcome.Ready
            ).preview
        val created = library.create(
            NewLexemeDraft(
                language = "ja",
                headword = "生",
                meaning = "新的同名词条",
                writtenReading = "せい",
                recallCue = "新加入",
                includeInStudyScope = true,
            ),
        ) as LexemeCreationOutcome.Created
        assertNull(created.recognitionDefault)
        assertTrue(database.lexemeDao().lexemeById(created.lexemeId)!!.learnerCreated)
        assertEquals("新加入", database.lexemeDao().lexemeById(created.lexemeId)!!.recallCue)
        assertTrue(database.lexemeDao().recognitionDefaultViolations().isEmpty())
        assertTrue(created.lexemeId != fixture.first.lexemeId && created.lexemeId != fixture.peer.lexemeId)
        assertTrue(created.externalUuid !in listOf(fixture.first.externalUuid, fixture.peer.externalUuid))

        // The new peer appears in a fresh preview and can be selected immediately.
        val refreshed = (
            reassignment.preview(fixture.trackId, fixture.versionUuid, fixture.secondOccurrenceId)
                as OccurrenceReassignmentPreviewOutcome.Ready
            ).preview
        assertTrue(refreshed.peers.any { it.lexemeId == created.lexemeId })
        assertEquals(created.lexemeId, refreshed.peers.single { it.lexemeId == created.lexemeId }.lexemeId)
        assertTrue(refreshed.peers.single { it.lexemeId == created.lexemeId }.learnerCreated)
        assertTrue(reassignment.apply(refreshed, created.lexemeId) is OccurrenceReassignmentApplyOutcome.Applied)
        val moved = lexemeDao.occurrences().single { it.occurrenceId == fixture.secondOccurrenceId }
        assertEquals(created.lexemeId, moved.lexemeId)
        assertTrue(moved.manuallyAssigned)
        assertNull(moved.contextualMeaning)
        assertNull(moved.provenance)
        // Creating a peer never steals the recognition default.
        assertEquals(1, lexemeDao.lexemeById(fixture.first.lexemeId)?.recognitionDefault)
        assertNull(lexemeDao.lexemeById(created.lexemeId)?.recognitionDefault)
        assertTrue(lexemeDao.recognitionDefaultViolations().isEmpty())
        // The clip still points at the same occurrence row.
        assertEquals(
            fixture.secondOccurrenceId,
            database.practiceClipDao().clipsForTrack(fixture.trackId).single().occurrenceId,
        )
        // Unused preview parameter check: the original preview had no new peer.
        assertTrue(preview.peers.none { it.lexemeId == created.lexemeId })
    }

    @Test
    fun stalePreviewsAreRejectedWithoutWriting() = runBlocking {
        // Missing occurrence / wrong song / wrong version / wrong range.
        val missing = reassignment.preview(1L, "missing", 999_999L)
        assertTrue(missing is OccurrenceReassignmentPreviewOutcome.Rejected)

        val fixture = seedFixture()
        val validPreview = (
            reassignment.preview(fixture.trackId, fixture.versionUuid, fixture.secondOccurrenceId)
                as OccurrenceReassignmentPreviewOutcome.Ready
            ).preview
        val before = snapshot(fixture)

        assertTrue(
            reassignment.preview(fixture.trackId, "another-version", fixture.secondOccurrenceId)
                is OccurrenceReassignmentPreviewOutcome.Rejected,
        )
        assertTrue(
            reassignment.preview(fixture.trackId + 1, fixture.versionUuid, fixture.secondOccurrenceId)
                is OccurrenceReassignmentPreviewOutcome.Rejected,
        )

        // Target missing or not a same-language/same-headword peer.
        assertTrue(
            reassignment.apply(validPreview, fixture.englishLexemeId) is OccurrenceReassignmentApplyOutcome.Stale,
        )
        assertTrue(
            reassignment.apply(validPreview, fixture.otherHeadLexemeId) is OccurrenceReassignmentApplyOutcome.Stale,
        )
        assertTrue(
            reassignment.apply(validPreview, fixture.first.lexemeId) is OccurrenceReassignmentApplyOutcome.Stale,
        )
        assertTrue(
            reassignment.apply(validPreview, 999_999L) is OccurrenceReassignmentApplyOutcome.Stale,
        )
        assertEquals(before, snapshot(fixture))

        // Manual state changed after preview.
        database.openHelper.writableDatabase.execSQL(
            "UPDATE occurrences SET manuallyAssigned = 1 WHERE id = ${fixture.secondOccurrenceId}",
        )
        assertTrue(
            reassignment.apply(validPreview, fixture.peer.lexemeId) is OccurrenceReassignmentApplyOutcome.Stale,
        )
        assertEquals(fixture.first.lexemeId, occurrence(fixture.secondOccurrenceId).lexemeId)
        database.openHelper.writableDatabase.execSQL(
            "UPDATE occurrences SET manuallyAssigned = 0 WHERE id = ${fixture.secondOccurrenceId}",
        )

        // Occurrence reassigned externally after preview.
        database.openHelper.writableDatabase.execSQL(
            "UPDATE occurrences SET lexemeId = ${fixture.peer.lexemeId} WHERE id = ${fixture.secondOccurrenceId}",
        )
        assertTrue(
            reassignment.apply(validPreview, fixture.peer.lexemeId) is OccurrenceReassignmentApplyOutcome.Stale,
        )
        assertEquals(fixture.peer.lexemeId, occurrence(fixture.secondOccurrenceId).lexemeId)
        database.openHelper.writableDatabase.execSQL(
            "UPDATE occurrences SET lexemeId = ${fixture.first.lexemeId} WHERE id = ${fixture.secondOccurrenceId}",
        )

        // Line text / surface changed after preview.
        database.openHelper.writableDatabase.execSQL(
            "UPDATE lyric_lines SET normalizedText = '😀生の音に、声を感じる' WHERE id = ${fixture.line.lyricLineId}",
        )
        assertTrue(
            reassignment.apply(validPreview, fixture.peer.lexemeId) is OccurrenceReassignmentApplyOutcome.Stale,
        )
        assertTrue(
            reassignment.preview(fixture.trackId, fixture.versionUuid, fixture.secondOccurrenceId)
                is OccurrenceReassignmentPreviewOutcome.Rejected,
        )
        database.openHelper.writableDatabase.execSQL(
            "UPDATE lyric_lines SET normalizedText = '${fixture.line.normalizedText}' WHERE id = ${fixture.line.lyricLineId}",
        )
        assertEquals(fixture.first.lexemeId, occurrence(fixture.secondOccurrenceId).lexemeId)

        // Occurrence deleted after preview.
        val freshPreview = (
            reassignment.preview(fixture.trackId, fixture.versionUuid, fixture.secondOccurrenceId)
                as OccurrenceReassignmentPreviewOutcome.Ready
            ).preview
        database.openHelper.writableDatabase.execSQL(
            "DELETE FROM occurrences WHERE id = ${fixture.secondOccurrenceId}",
        )
        assertTrue(
            reassignment.apply(freshPreview, fixture.peer.lexemeId) is OccurrenceReassignmentApplyOutcome.Stale,
        )
        assertTrue(lexemeDao.occurrences().none { it.occurrenceId == fixture.secondOccurrenceId })
        assertEquals(before.lexemes, lexemeDao.lexemes())
    }

    @Test
    fun versionSwitchMakesPreviewStaleAndWritesNothing() = runBlocking {
        val fixture = seedFixture()
        val preview = (
            reassignment.preview(fixture.trackId, fixture.versionUuid, fixture.secondOccurrenceId)
                as OccurrenceReassignmentPreviewOutcome.Ready
            ).preview
        val before = snapshot(fixture)
        val newVersion = database.lyricVersionDao().createVersion(
            trackId = fixture.trackId,
            displayName = "第二版",
            primaryLanguage = "ja",
            createdAt = 50L,
        )
        assertEquals(
            1,
            database.trackLyricStateDao().activate(
                fixture.trackId,
                fixture.versionUuid,
                newVersion.versionUuid,
            ),
        )
        assertTrue(
            reassignment.apply(preview, fixture.peer.lexemeId) is OccurrenceReassignmentApplyOutcome.Stale,
        )
        assertTrue(
            reassignment.preview(fixture.trackId, fixture.versionUuid, fixture.secondOccurrenceId)
                is OccurrenceReassignmentPreviewOutcome.Rejected,
        )
        assertEquals(before, snapshot(fixture))
    }

    @Test
    fun legacyCollisionSpanIsRejectedForReassignmentAndProtectedFromReextraction() = runBlocking {
        val fixture = seedFixture()
        val preview = (
            reassignment.preview(fixture.trackId, fixture.versionUuid, fixture.secondOccurrenceId)
                as OccurrenceReassignmentPreviewOutcome.Ready
            ).preview
        val firstBefore = occurrence(fixture.firstOccurrenceId)
        val clipBefore = database.practiceClipDao().clipsForTrack(fixture.trackId)

        // Simulate a pre-existing legacy same-range collision kept by the v15 upgrade.
        database.openHelper.writableDatabase.execSQL(
            "UPDATE occurrences SET legacySpanSlot = 77 WHERE id = ${fixture.secondOccurrenceId}",
        )
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO occurrences (lexemeId, lyricLineId, language, surface, utf16Start, utf16End, " +
                "contextualMeaning, provenance, createdAt, manuallyAssigned, legacySpanSlot) " +
                "VALUES (${fixture.peer.lexemeId}, ${fixture.line.lyricLineId}, 'ja', '生', " +
                "${fixture.secondStart}, ${fixture.secondEnd}, NULL, NULL, 10, 0, 88)",
        )
        val collided = occurrence(fixture.secondOccurrenceId)
        assertEquals(77L, collided.legacySpanSlot)
        assertTrue(
            reassignment.preview(fixture.trackId, fixture.versionUuid, fixture.secondOccurrenceId)
                is OccurrenceReassignmentPreviewOutcome.Rejected,
        )
        assertTrue(
            reassignment.apply(preview, fixture.peer.lexemeId) is OccurrenceReassignmentApplyOutcome.Stale,
        )
        assertEquals(2, lexemeDao.occurrencesAtSpan(fixture.line.lyricLineId, fixture.secondStart, fixture.secondEnd).size)
        assertEquals(collided, occurrence(fixture.secondOccurrenceId))
        assertEquals(firstBefore, occurrence(fixture.firstOccurrenceId))
        assertEquals(clipBefore, database.practiceClipDao().clipsForTrack(fixture.trackId))

        // Re-extraction reports the collision as unresolved and never picks a winner.
        val reextraction = reextractionSource()
        val rePreview = (
            reextraction.preview(fixture.trackId, fixture.versionUuid) as ReextractionPreviewOutcome.Ready
            ).preview
        assertTrue(
            rePreview.changes.any {
                it.kind == ReextractionChangeKind.UNRESOLVED_OVERLAP &&
                    it.before?.occurrenceId == fixture.secondOccurrenceId
            },
        )
        assertTrue(
            rePreview.changes.none {
                (it.kind == ReextractionChangeKind.REPLACEMENT || it.kind == ReextractionChangeKind.REMOVAL) &&
                    it.before?.occurrenceId == fixture.secondOccurrenceId
            },
        )
        assertTrue(reextraction.apply(ReextractionBatchPreview(listOf(rePreview))) is ReextractionApplyOutcome.Applied)
        assertEquals(2, lexemeDao.occurrencesAtSpan(fixture.line.lyricLineId, fixture.secondStart, fixture.secondEnd).size)
        assertEquals(collided, occurrence(fixture.secondOccurrenceId))
        assertEquals(firstBefore, occurrence(fixture.firstOccurrenceId))
        assertEquals(clipBefore, database.practiceClipDao().clipsForTrack(fixture.trackId))
    }

    @Test
    fun defaultChangeIsTransactionalAndAffectsOnlyFutureRecognitionAndNewSpans() = runBlocking {
        val fixture = seedFixture()
        // Reassign just the second 生 first; both histories and the clip stay.
        val secondPreview = (
            reassignment.preview(fixture.trackId, fixture.versionUuid, fixture.secondOccurrenceId)
                as OccurrenceReassignmentPreviewOutcome.Ready
            ).preview
        assertTrue(reassignment.apply(secondPreview, fixture.peer.lexemeId) is OccurrenceReassignmentApplyOutcome.Applied)
        val eventsBefore = database.reviewEventDao().events()
        val statesBefore = database.reviewStateDao().states()
        val clipBefore = database.practiceClipDao().clipsForTrack(fixture.trackId)
        val occurrencesBefore = lexemeDao.occurrences()

        // Stale expected default, wrong group and current default are rejected without writing.
        assertTrue(
            reassignment.changeRecognitionDefault(
                "ja", "生", "stale-default-uuid", fixture.thirdPeer.lexemeId,
            ) is RecognitionDefaultOutcome.Stale,
        )
        assertTrue(
            reassignment.changeRecognitionDefault(
                "ja", "生", fixture.first.externalUuid, fixture.englishLexemeId,
            ) is RecognitionDefaultOutcome.Stale,
        )
        assertTrue(
            reassignment.changeRecognitionDefault(
                "ja", "生", fixture.first.externalUuid, fixture.first.lexemeId,
            ) is RecognitionDefaultOutcome.Stale,
        )
        assertEquals(1, lexemeDao.lexemeById(fixture.first.lexemeId)?.recognitionDefault)
        assertNull(lexemeDao.lexemeById(fixture.peer.lexemeId)?.recognitionDefault)
        assertTrue(lexemeDao.recognitionDefaultViolations().isEmpty())

        // Valid transfer: old marker NULL, new marker 1, exactly one default, no zero markers.
        val applied = reassignment.changeRecognitionDefault(
            language = "ja",
            normalizedForm = "生",
            expectedCurrentExternalUuid = fixture.first.externalUuid,
            targetLexemeId = fixture.peer.lexemeId,
        ) as RecognitionDefaultOutcome.Applied
        assertEquals(fixture.first.lexemeId, applied.previousLexemeId)
        assertEquals(fixture.peer.lexemeId, applied.newLexemeId)
        assertNull(lexemeDao.lexemeById(fixture.first.lexemeId)?.recognitionDefault)
        assertEquals(1, lexemeDao.lexemeById(fixture.peer.lexemeId)?.recognitionDefault)
        assertNull(lexemeDao.lexemeById(fixture.thirdPeer.lexemeId)?.recognitionDefault)
        assertEquals(fixture.peer.lexemeId, lexemeDao.findLexeme("ja", "生")?.lexemeId)
        assertTrue(lexemeDao.recognitionDefaultViolations().isEmpty())
        // Existing occurrences, clip, histories and preferences stay unchanged.
        assertEquals(occurrencesBefore, lexemeDao.occurrences())
        assertEquals(clipBefore, database.practiceClipDao().clipsForTrack(fixture.trackId))
        assertEquals(eventsBefore, database.reviewEventDao().events())
        assertEquals(statesBefore, database.reviewStateDao().states())

        // A new song uses the new default for every newly recognized 生.
        val service = LexemeExtractionService(
            lexemeDao = lexemeDao,
            languagePackRepository = LanguagePackRepositoryImpl(database.languagePackDao()),
            registry = LanguagePackRegistry(),
        )
        val newTrackId = seedSong("t08-new-song", "😀生の音に、生を感じる")
        val newVersionUuid = requireNotNull(database.trackDao().activeVersionUuidFor(newTrackId))
        service.extractTrack(newTrackId, newVersionUuid) as LexemeExtractionResult.Extracted
        val newLine = lexemeDao.lyricLinesForVersion(newTrackId, newVersionUuid).single()
        val newOccurrences = lexemeDao.occurrencesForLine(newLine.lyricLineId)
        assertEquals(2, newOccurrences.count { it.surface == "生" })
        assertTrue(newOccurrences.filter { it.surface == "生" }.all { it.lexemeId == fixture.peer.lexemeId })
        assertTrue(newOccurrences.filter { it.surface == "生" }.none { it.manuallyAssigned })
        // Original song keeps its own links: first 生 still A, second 生 still B manual.
        assertEquals(fixture.first.lexemeId, occurrence(fixture.firstOccurrenceId).lexemeId)
        assertFalse(occurrence(fixture.firstOccurrenceId).manuallyAssigned)
        assertEquals(fixture.peer.lexemeId, occurrence(fixture.secondOccurrenceId).lexemeId)
        assertTrue(occurrence(fixture.secondOccurrenceId).manuallyAssigned)

        // Re-extracting the original keeps the manual link and existing occurrences.
        val reextraction = reextractionSource()
        val rePreview = (
            reextraction.preview(fixture.trackId, fixture.versionUuid) as ReextractionPreviewOutcome.Ready
            ).preview
        assertTrue(rePreview.changes.isEmpty())
        assertTrue(reextraction.apply(ReextractionBatchPreview(listOf(rePreview))) is ReextractionApplyOutcome.Applied)
        assertEquals(fixture.first.lexemeId, occurrence(fixture.firstOccurrenceId).lexemeId)
        assertEquals(fixture.peer.lexemeId, occurrence(fixture.secondOccurrenceId).lexemeId)
        assertTrue(occurrence(fixture.secondOccurrenceId).manuallyAssigned)
        assertFalse(occurrence(fixture.firstOccurrenceId).manuallyAssigned)
        assertEquals(clipBefore, database.practiceClipDao().clipsForTrack(fixture.trackId))

        // A newly added line in the original version uses the current default B.
        database.trackDao().insertLyricLinesForVersion(
            fixture.trackId,
            fixture.versionUuid,
            listOf(
                LyricLineEntity(
                    trackId = fixture.trackId,
                    versionUuid = fixture.versionUuid,
                    lineOrder = 2,
                    rawStartTimeMs = 4_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 2,
                    rawText = "[00:04.00]生を感じる",
                    startTimeMs = 4_000L,
                    endTimeMs = 6_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = "生を感じる",
                    language = "ja",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = "ja|生を感じる|1",
                ),
            ),
        )
        val addedPreview = (
            reextraction.preview(fixture.trackId, fixture.versionUuid) as ReextractionPreviewOutcome.Ready
            ).preview
        assertTrue(addedPreview.additions.any { it.proposed?.surface == "生" })
        assertTrue(reextraction.apply(ReextractionBatchPreview(listOf(addedPreview))) is ReextractionApplyOutcome.Applied)
        val addedLine = lexemeDao.lyricLinesForVersion(fixture.trackId, fixture.versionUuid)
            .single { it.lineOrder == 2 }
        val addedOccurrence = lexemeDao.occurrencesForLine(addedLine.lyricLineId).single { it.surface == "生" }
        assertEquals(fixture.peer.lexemeId, addedOccurrence.lexemeId)
        assertFalse(addedOccurrence.manuallyAssigned)
        // The manual second 生 and non-manual first 生 are still untouched.
        assertEquals(fixture.first.lexemeId, occurrence(fixture.firstOccurrenceId).lexemeId)
        assertEquals(fixture.peer.lexemeId, occurrence(fixture.secondOccurrenceId).lexemeId)
        assertTrue(occurrence(fixture.secondOccurrenceId).manuallyAssigned)
        assertEquals(clipBefore, database.practiceClipDao().clipsForTrack(fixture.trackId))
        assertTrue(lexemeDao.recognitionDefaultViolations().isEmpty())
    }

    @Test
    fun defaultChangeAndManualLinkSurviveReopen() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "t08-reopen-${System.nanoTime()}.db"
        val path = context.getDatabasePath(name)
        try {
            var db = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
                .allowMainThreadQueries()
                .build()
            var repo = RoomOccurrenceReassignmentRepository(db)
            var counter = 0
            var lib = RoomLexemeLibraryRepository(
                db,
                now = { 1_000L + counter },
                newExternalUuid = {
                    counter++
                    "t08-reopen-uuid-$counter"
                },
            )
            val seeded = seedOn(db, lib, "t08-reopen-song")
            val preview = (
                repo.preview(seeded.trackId, seeded.versionUuid, seeded.secondOccurrenceId)
                    as OccurrenceReassignmentPreviewOutcome.Ready
                ).preview
            assertTrue(repo.apply(preview, seeded.peer.lexemeId) is OccurrenceReassignmentApplyOutcome.Applied)
            assertTrue(
                repo.changeRecognitionDefault(
                    "ja", "生", seeded.first.externalUuid, seeded.peer.lexemeId,
                ) is RecognitionDefaultOutcome.Applied,
            )
            val clipBefore = db.practiceClipDao().clipsForTrack(seeded.trackId)
            val eventsBefore = db.reviewEventDao().events()
            val statesBefore = db.reviewStateDao().states()
            db.close()

            db = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
                .allowMainThreadQueries()
                .build()
            repo = RoomOccurrenceReassignmentRepository(db)
            val dao = db.lexemeDao()
            assertNull(dao.lexemeById(seeded.first.lexemeId)?.recognitionDefault)
            assertEquals(1, dao.lexemeById(seeded.peer.lexemeId)?.recognitionDefault)
            assertEquals(seeded.peer.lexemeId, dao.findLexeme("ja", "生")?.lexemeId)
            assertTrue(dao.recognitionDefaultViolations().isEmpty())
            val occurrences = dao.occurrences()
            assertEquals(
                seeded.first.lexemeId,
                occurrences.single { it.occurrenceId == seeded.firstOccurrenceId }.lexemeId,
            )
            assertFalse(occurrences.single { it.occurrenceId == seeded.firstOccurrenceId }.manuallyAssigned)
            assertEquals(
                seeded.peer.lexemeId,
                occurrences.single { it.occurrenceId == seeded.secondOccurrenceId }.lexemeId,
            )
            assertTrue(occurrences.single { it.occurrenceId == seeded.secondOccurrenceId }.manuallyAssigned)
            assertEquals(clipBefore, db.practiceClipDao().clipsForTrack(seeded.trackId))
            assertEquals(eventsBefore, db.reviewEventDao().events())
            assertEquals(statesBefore, db.reviewStateDao().states())
            // Reopening after a preview alone never applies anything.
            val nextPreview = (
                repo.preview(seeded.trackId, seeded.versionUuid, seeded.firstOccurrenceId)
                    as OccurrenceReassignmentPreviewOutcome.Ready
                ).preview
            assertEquals(seeded.first.lexemeId, nextPreview.current.lexemeId)
            assertTrue(nextPreview.manuallyAssigned.not())
            assertEquals(seeded.first.lexemeId, dao.occurrences().single { it.occurrenceId == seeded.firstOccurrenceId }.lexemeId)
            db.close()
        } finally {
            path.delete()
            File(path.path + "-wal").delete()
            File(path.path + "-shm").delete()
            File(path.path + "-journal").delete()
        }
    }

    // --- fixture helpers ----------------------------------------------------

    private data class Fixture(
        val trackId: Long,
        val versionUuid: String,
        val line: LyricLineEntity,
        val first: LexemeEntity,
        val peer: LexemeEntity,
        val thirdPeer: LexemeEntity,
        val englishLexemeId: Long,
        val otherHeadLexemeId: Long,
        val firstOccurrenceId: Long,
        val secondOccurrenceId: Long,
        val clipId: Long,
        val firstStart: Int,
        val firstEnd: Int,
        val secondStart: Int,
        val secondEnd: Int,
    )

    private data class Snapshot(
        val lexemes: List<LexemeEntity>,
        val occurrences: List<OccurrenceEntity>,
        val clips: List<PracticeClipEntity>,
        val events: List<ReviewEventEntity>,
        val states: List<ReviewStateEntity>,
        val preferences: List<Pair<Long, String>>,
    )

    private suspend fun seedFixture(): Fixture {
        val fixture = seedOn(database, library, "t08-song-${System.nanoTime()}")
        return fixture
    }

    private suspend fun seedOn(
        db: LyricAutopsyDatabase,
        lib: RoomLexemeLibraryRepository,
        externalUuid: String,
    ): Fixture {
        val dao = db.lexemeDao()
        val lineText = "😀生の音に、生を感じる"
        val trackId = seedSongOn(db, externalUuid, lineText)
        val versionUuid = requireNotNull(db.trackDao().activeVersionUuidFor(trackId))
        val line = dao.lyricLinesForVersion(trackId, versionUuid).single()
        val firstStart = line.normalizedText.indexOf("生")
        val firstEnd = firstStart + 1
        val secondStart = line.normalizedText.indexOf("生", firstEnd)
        val secondEnd = secondStart + 1
        assertEquals(2, firstStart)
        assertEquals(7, secondStart)

        val first = lib.create(
            NewLexemeDraft(
                language = "ja",
                headword = "生",
                meaning = "生的；未经加工的",
                writtenReading = "なま",
                includeInStudyScope = true,
            ),
        ) as LexemeCreationOutcome.Created
        val peer = lib.create(
            NewLexemeDraft(
                language = "ja",
                headword = "生",
                meaning = "生命；人生",
                writtenReading = "せい",
                includeInStudyScope = true,
            ),
        ) as LexemeCreationOutcome.Created
        val thirdPeer = lib.create(
            NewLexemeDraft(
                language = "ja",
                headword = "生",
                meaning = "样子；派头",
                writtenReading = "しょう",
                includeInStudyScope = false,
            ),
        ) as LexemeCreationOutcome.Created
        val englishLexemeId = dao.insertLexeme(
            LexemeEntity(
                externalUuid = "t08-en-${System.nanoTime()}",
                language = "en",
                normalizedForm = "生",
                displayForm = "生",
                partOfSpeech = null,
                ipa = "/sei/",
                reading = null,
                baseMeaning = "English peer",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 10L,
                recognitionDefault = 1,
            ),
        )
        val otherHeadLexemeId = dao.insertLexeme(
            LexemeEntity(
                externalUuid = "t08-other-${System.nanoTime()}",
                language = "ja",
                normalizedForm = "残る",
                displayForm = "残る",
                partOfSpeech = "五段動詞",
                ipa = null,
                reading = "のこる",
                baseMeaning = "留下；残留",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 11L,
                recognitionDefault = 1,
            ),
        )
        val ids = dao.insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = first.lexemeId,
                    lyricLineId = line.lyricLineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = firstStart,
                    utf16End = firstEnd,
                    contextualMeaning = "生的；未经加工的",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 10L,
                ),
                OccurrenceEntity(
                    lexemeId = first.lexemeId,
                    lyricLineId = line.lyricLineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = secondStart,
                    utf16End = secondEnd,
                    contextualMeaning = "生的；未经加工的",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 10L,
                ),
            ),
        )
        val clipId = db.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "t08-clip-${System.nanoTime()}",
                trackId = trackId,
                sourceVersionUuid = versionUuid,
                lyricLineId = line.lyricLineId,
                lineKey = line.lineKey,
                lineOrder = 1,
                contextText = line.normalizedText,
                occurrenceId = ids[1],
                utf16Start = secondStart,
                utf16End = secondEnd,
                selectedText = "生",
                name = "第二处 生",
                startMs = 1200L,
                endMs = 2400L,
                source = PRACTICE_CLIP_SOURCE_SONG,
                estimated = false,
                createdAt = 20L,
            ),
        )
        seedHistory(db, first.lexemeId, ReviewRating.KNOW, 100L)
        seedHistory(db, peer.lexemeId, ReviewRating.FUZZY, 200L)
        db.studyScopeDao().upsertPreference(first.lexemeId, "FORCE")
        db.studyScopeDao().upsertPreference(peer.lexemeId, "IGNORE")

        val firstRow = requireNotNull(dao.lexemeById(first.lexemeId))
        val peerRow = requireNotNull(dao.lexemeById(peer.lexemeId))
        val thirdRow = requireNotNull(dao.lexemeById(thirdPeer.lexemeId))
        return Fixture(
            trackId = trackId,
            versionUuid = versionUuid,
            line = line,
            first = firstRow,
            peer = peerRow,
            thirdPeer = thirdRow,
            englishLexemeId = englishLexemeId,
            otherHeadLexemeId = otherHeadLexemeId,
            firstOccurrenceId = ids[0],
            secondOccurrenceId = ids[1],
            clipId = clipId,
            firstStart = firstStart,
            firstEnd = firstEnd,
            secondStart = secondStart,
            secondEnd = secondEnd,
        )
    }

    private suspend fun seedSong(externalUuid: String, text: String): Long =
        seedSongOn(database, externalUuid, text)

    private suspend fun seedSongOn(db: LyricAutopsyDatabase, externalUuid: String, text: String): Long {
        val trackId = db.trackDao().insertTrack(
            TrackEntity(
                externalUuid = externalUuid,
                title = "夕暮れの駅",
                artist = "青葉 航",
                durationMs = 40_000L,
                primaryLanguage = "ja",
                isMixedLanguage = false,
                sourceFingerprint = "fp-$externalUuid",
                createdAt = 1_700_000_000_000L,
            ),
        )
        val versionUuid = requireNotNull(db.trackDao().activeVersionUuidFor(trackId))
        db.trackDao().insertLyricLinesForVersion(
            trackId,
            versionUuid,
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    versionUuid = versionUuid,
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = "[00:01.00]$text",
                    startTimeMs = 1_000L,
                    endTimeMs = 3_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = text,
                    language = "ja",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = "ja|$text|1",
                ),
            ),
        )
        return trackId
    }

    private suspend fun seedHistory(
        db: LyricAutopsyDatabase,
        lexemeId: Long,
        rating: ReviewRating,
        at: Long,
    ) {
        db.reviewRecordingDao().record(
            event = ReviewEventEntity(
                externalUuid = "t08-event-$lexemeId-$at",
                lexemeId = lexemeId,
                initialRating = rating.storageKey,
                finalRating = rating.storageKey,
                wasRerated = false,
                detailOpened = true,
                occurredAt = at,
                responseTimeMs = null,
                schedulerVersion = "t08-test",
            ),
            state = ReviewStateEntity(
                lexemeId = lexemeId,
                lastRating = rating.storageKey,
                lastReviewedAt = at,
                dueAt = at + 86_400_000L,
                reviewCount = 0,
                updatedAt = at,
            ),
        )
    }

    private suspend fun reextractionSource(): RoomReextractionPreviewSource {
        val packs = LanguagePackRepositoryImpl(database.languagePackDao())
        packs.ensureSeeded()
        return RoomReextractionPreviewSource(database, packs, LanguagePackRegistry())
    }

    private suspend fun snapshot(fixture: Fixture): Snapshot = Snapshot(
        lexemes = lexemeDao.lexemes(),
        occurrences = lexemeDao.occurrences(),
        clips = database.practiceClipDao().clipsForTrack(fixture.trackId),
        events = database.reviewEventDao().events(),
        states = database.reviewStateDao().states(),
        preferences = preferences(),
    )

    private suspend fun occurrence(occurrenceId: Long): OccurrenceEntity =
        lexemeDao.occurrences().single { it.occurrenceId == occurrenceId }

    private suspend fun preferences(): List<Pair<Long, String>> =
        database.openHelper.readableDatabase.query(
            "SELECT lexemeId, preference FROM lexeme_study_preferences ORDER BY lexemeId ASC",
            emptyArray(),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1))
            }
        }

    private suspend fun UserContentRepositoryImpl.noteFor(lexemeId: Long): String? =
        observeReviewUserContent(this, lexemeId).first()?.note
}
