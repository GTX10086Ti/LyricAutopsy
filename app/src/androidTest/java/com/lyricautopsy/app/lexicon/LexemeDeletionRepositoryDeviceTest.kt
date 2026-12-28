package com.lyricautopsy.app.lexicon

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_SONG
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.PronunciationPackEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.data.ReviewEventEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.library.LexemeCreationOutcome
import com.lyricautopsy.app.library.NewLexemeDraft
import com.lyricautopsy.app.library.RoomLexemeLibraryRepository
import com.lyricautopsy.app.migration.DefaultMigrationImportService
import com.lyricautopsy.app.migration.InMemoryMigrationImportAudioStore
import com.lyricautopsy.app.migration.MigrationAppIdentity
import com.lyricautopsy.app.migration.MigrationAudioPackager
import com.lyricautopsy.app.migration.MigrationAudioReader
import com.lyricautopsy.app.migration.MigrationGrammarExportSource
import com.lyricautopsy.app.migration.MigrationImportMode
import com.lyricautopsy.app.migration.MigrationImportPrepared
import com.lyricautopsy.app.migration.MigrationImportRead
import com.lyricautopsy.app.migration.MigrationLexemeExportSource
import com.lyricautopsy.app.migration.MigrationMediaPolicy
import com.lyricautopsy.app.migration.MigrationPackageAssembler
import com.lyricautopsy.app.migration.MigrationPackageAssembly
import com.lyricautopsy.app.migration.MigrationPackageAssemblyResult
import com.lyricautopsy.app.migration.MigrationPracticeClipExportSource
import com.lyricautopsy.app.migration.MigrationReviewExportSource
import com.lyricautopsy.app.migration.MigrationTrackExportSource
import com.lyricautopsy.app.migration.MigrationUserContentExportSource
import com.lyricautopsy.app.migration.MigrationVocabularyExportSource
import com.lyricautopsy.app.migration.RoomMigrationAudioExportSource
import com.lyricautopsy.app.migration.RoomMigrationGrammarExportSource
import com.lyricautopsy.app.migration.RoomMigrationLexemeExportSource
import com.lyricautopsy.app.migration.RoomMigrationPracticeClipExportSource
import com.lyricautopsy.app.migration.RoomMigrationReviewExportSource
import com.lyricautopsy.app.migration.RoomMigrationTrackExportSource
import com.lyricautopsy.app.migration.RoomMigrationUserContentExportSource
import com.lyricautopsy.app.migration.RoomMigrationVocabularyExportSource
import com.lyricautopsy.app.review.ReviewRating
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 09 · Stories 32, 34–36 · Checks 23, 39.
 *
 * Real Room v16 repository contract over the shared seeded library: preview
 * every affected song/version, personal data, history, audio and practice clip
 * without writes; require a successor when deleting a default with survivors;
 * prove choosing a successor alone moves no links; commit explicit reassignment
 * or unlink-all together with deletion and default transfer; reclaim only
 * unreferenced personal files; reject stale previews; roll back injected
 * failures; and round-trip through reopen and backup restore.
 */
@RunWith(AndroidJUnit4::class)
class LexemeDeletionRepositoryDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var library: RoomLexemeLibraryRepository
    private lateinit var deletion: RoomLexemeDeletionRepository
    private lateinit var root: File
    private var uuidCounter = 0
    private val cleanups = mutableListOf<() -> Unit>()

    @Before
    fun openInMemoryDatabase() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        root = File(context.cacheDir, "t09-root-${System.nanoTime()}").apply { mkdirs() }
        uuidCounter = 0
        library = RoomLexemeLibraryRepository(
            database = database,
            now = { 1_000L + uuidCounter },
            newExternalUuid = {
                uuidCounter += 1
                "t09-uuid-$uuidCounter"
            },
        )
        deletion = RoomLexemeDeletionRepository(database, managedFileRoot = root)
    }

    @After
    fun cleanUp() {
        runCatching { database.close() }
        runCatching { root.deleteRecursively() }
        cleanups.asReversed().forEach { runCatching(it) }
        cleanups.clear()
    }

    @Test
    fun previewListsSongsActiveInactivePersonalHistoryAudioAndCancelWritesNothing() = runBlocking {
        val fixture = seedSharedLibrary()
        val before = snapshot()
        val ready = deletion.preview(fixture.sourceId) as LexemeDeletionPreviewOutcome.Ready
        val preview = ready.preview

        assertTrue(preview.learnerCreated)
        assertTrue(preview.isRecognitionDefault)
        assertTrue(preview.requiresSuccessor)
        assertEquals(fixture.sourceExternalUuid, preview.currentDefaultExternalUuid)
        assertEquals(listOf(fixture.peerId), preview.peers.map { it.lexemeId })
        assertEquals("せい", preview.peers.single().effectiveReading)

        // Every affected song and active/inactive version is enumerated.
        assertEquals(4, preview.occurrenceCount)
        assertEquals(3, preview.activeOccurrenceCount)
        assertEquals(1, preview.inactiveOccurrenceCount)
        assertEquals(2, preview.affectedSongs.size)
        val firstSong = preview.affectedSongs.single { it.trackId == fixture.track1Id }
        assertEquals("夕暮れの駅", firstSong.songTitle)
        assertEquals(3, firstSong.occurrenceCount)
        assertEquals(2, firstSong.activeOccurrenceCount)
        assertEquals(1, firstSong.inactiveOccurrenceCount)
        assertTrue(firstSong.versionLabels.any { it.startsWith("当前版本") })
        assertTrue(firstSong.versionLabels.any { it.startsWith("非当前版本") && it.contains("旧版") })
        val secondSong = preview.affectedSongs.single { it.trackId == fixture.track2Id }
        assertEquals("青い夜", secondSong.songTitle)
        assertEquals(1, secondSong.occurrenceCount)
        assertEquals(1, secondSong.activeOccurrenceCount)
        assertEquals(0, secondSong.inactiveOccurrenceCount)

        val inactive = preview.occurrences.single { it.occurrenceId == fixture.inactiveOccurrenceId }
        assertFalse(inactive.versionActive)
        assertEquals("旧版", inactive.versionDisplayName)
        assertEquals("生を見る", inactive.lineText)
        assertEquals("看见生命", inactive.translationText)
        assertEquals(0, inactive.utf16Start)
        assertEquals(1, inactive.utf16End)
        assertEquals("生", inactive.surface)
        val activeSecond = preview.occurrences.single { it.occurrenceId == fixture.activeSecondOccurrenceId }
        assertTrue(activeSecond.versionActive)
        assertTrue(activeSecond.manuallyAssigned)
        assertEquals("从真实的声音里，感受生命。", activeSecond.translationText)
        assertEquals(5, activeSecond.utf16Start)
        assertEquals(6, activeSecond.utf16End)
        assertEquals(listOf(fixture.activeClipId), activeSecond.clipIds)

        // Practice clips and playable ranges are previewed as preserved.
        assertEquals(2, preview.clips.size)
        val clip = preview.clips.single { it.clipId == fixture.activeClipId }
        assertEquals(fixture.activeSecondOccurrenceId, clip.occurrenceId)
        assertEquals(1_200L, clip.startMs)
        assertEquals(2_400L, clip.endMs)
        assertEquals("生", clip.selectedText)
        assertEquals(PRACTICE_CLIP_SOURCE_SONG, clip.source)

        // Personal data, history and pending requests are reported.
        assertEquals("第一处笔记", preview.personal.note)
        assertEquals(Familiarity.LEARNING.storageKey, preview.personal.familiarity)
        assertTrue(preview.personal.hidden)
        assertEquals(listOf("jlpt"), preview.personal.tags)
        assertEquals("纠正释义", preview.personal.corrections.single().value)
        assertEquals("FORCE", preview.personal.studyPreference)
        assertTrue(preview.personal.pronunciationFlagged)
        assertEquals("nama", preview.personal.readingNote)
        assertEquals(1, preview.personal.pendingRequestCount)
        assertEquals(2, preview.history.reviewEventCount)
        assertEquals(listOf("KNOW×2"), preview.history.ratingSummary)
        assertEquals(2, preview.history.state?.reviewCount)
        assertEquals(ReviewRating.KNOW.storageKey, preview.history.state?.lastRating)

        // Audio links distinguish shared, sole-personal and pack recordings.
        assertEquals(3, preview.audio.size)
        val shared = preview.audio.single { it.recordingUuid == "rec-shared" }
        assertTrue(shared.sharedWithOtherTargets)
        assertFalse(shared.reclaimsPersonalRecording)
        assertEquals("我选的", shared.customLabel)
        assertTrue(shared.preferred)
        val sole = preview.audio.single { it.recordingUuid == "rec-sole" }
        assertFalse(sole.sharedWithOtherTargets)
        assertTrue(sole.reclaimsPersonalRecording)
        assertEquals("personal/sole.mp3", sole.relativePath)
        val pack = preview.audio.single { it.recordingUuid == "rec-pack" }
        assertEquals("pack-1", pack.packUuid)
        assertEquals("日语基础包", pack.packDisplayName)
        assertFalse(pack.reclaimsPersonalRecording)
        assertEquals(1, preview.reclaimablePersonalFileCount)

        // Extracted rows and missing ids are refused.
        assertTrue(
            deletion.preview(fixture.extractedLexemeId) is LexemeDeletionPreviewOutcome.Rejected,
        )
        assertTrue(deletion.preview(999_999L) is LexemeDeletionPreviewOutcome.Rejected)

        // Nothing was written by previews or cancel.
        assertEquals(before, snapshot())
        assertTrue(File(root, "personal/shared.mp3").isFile)
        assertTrue(File(root, "personal/sole.mp3").isFile)
        assertTrue(File(root, "packs/ja/gen-1/pack.mp3").isFile)

        // A learner-created entry without lyrics previews cleanly.
        val noLyrics = library.create(
            NewLexemeDraft(language = "ja", headword = "残って", writtenReading = "のこって"),
        ) as LexemeCreationOutcome.Created
        val noLyricsPreview = (
            deletion.preview(noLyrics.lexemeId) as LexemeDeletionPreviewOutcome.Ready
            ).preview
        assertTrue(noLyricsPreview.occurrences.isEmpty())
        assertFalse(noLyricsPreview.requiresSuccessor)
    }

    @Test
    fun requiresSuccessorForDeletedDefaultAndSelectingSuccessorAloneMovesNoLinks() = runBlocking {
        val fixture = seedSharedLibrary()
        val preview = (
            deletion.preview(fixture.sourceId) as LexemeDeletionPreviewOutcome.Ready
            ).preview
        val before = snapshot()
        val missingSuccessor = deletion.delete(
            LexemeDeletionRequest(
                preview = preview,
                linkPlan = LexemeDeletionLinkPlan.UnlinkAll,
                successorLexemeId = null,
            ),
        )
        assertTrue(missingSuccessor is LexemeDeletionApplyOutcome.Rejected)
        assertEquals(before, snapshot())

        val peerBefore = requireNotNull(database.lexemeDao().lexemeById(fixture.peerId))
        val peerOwnOccurrenceBefore = database.lexemeDao().occurrences()
            .single { it.occurrenceId == fixture.peerOwnOccurrenceId }
        val peerEventsBefore = database.reviewEventDao().eventsForLexeme(fixture.peerId)
        val peerStateBefore = database.reviewStateDao().stateFor(fixture.peerId)
        val clipsBefore = database.practiceClipDao().clipsForTrack(fixture.track1Id) +
            database.practiceClipDao().clipsForTrack(fixture.track2Id)
        val linesBefore = dump("lyric_lines")

        val outcome = deletion.delete(
            LexemeDeletionRequest(
                preview = preview,
                linkPlan = LexemeDeletionLinkPlan.UnlinkAll,
                successorLexemeId = fixture.peerId,
            ),
        ) as LexemeDeletionApplyOutcome.Deleted
        assertEquals(fixture.sourceId, outcome.lexemeId)
        assertEquals(4, outcome.unlinkedOccurrences)
        assertEquals(0, outcome.reassignedOccurrences)
        assertEquals(fixture.peerId, outcome.successorLexemeId)
        assertTrue(outcome.defaultTransferred)
        assertEquals(1, outcome.reclaimedPersonalFiles)

        // Source lexeme is gone; the successor is the sole default and gained no moved links.
        assertNull(database.lexemeDao().lexemeById(fixture.sourceId))
        assertNull(database.lexemeDao().findByExternalUuid(fixture.sourceExternalUuid))
        assertEquals(1, database.lexemeDao().lexemeById(fixture.peerId)?.recognitionDefault)
        assertEquals(fixture.peerId, database.lexemeDao().findLexeme("ja", "生")?.lexemeId)
        assertTrue(database.lexemeDao().recognitionDefaultViolations().isEmpty())
        assertEquals(
            listOf(peerOwnOccurrenceBefore),
            database.lexemeDao().occurrences().filter { it.lexemeId == fixture.peerId },
        )
        assertTrue(
            database.lexemeDao().occurrences().none {
                it.occurrenceId in fixture.sourceOccurrenceIds
            },
        )
        assertEquals(requireNotNull(peerBefore).copy(recognitionDefault = 1), database.lexemeDao().lexemeById(fixture.peerId))
        assertEquals(peerEventsBefore, database.reviewEventDao().eventsForLexeme(fixture.peerId))
        assertEquals(peerStateBefore, database.reviewStateDao().stateFor(fixture.peerId))

        // Lyrics, translations and timing are untouched; clips survive detached but playable.
        assertEquals(linesBefore, dump("lyric_lines"))
        val clipsAfter = database.practiceClipDao().clipsForTrack(fixture.track1Id) +
            database.practiceClipDao().clipsForTrack(fixture.track2Id)
        assertEquals(2, clipsAfter.size)
        clipsAfter.forEach { after ->
            val beforeClip = clipsBefore.single { it.id == after.id }
            assertEquals(beforeClip.copy(occurrenceId = null), after)
            assertNull(after.occurrenceId)
            assertTrue(after.endMs > after.startMs)
        }
        assertEquals(1_200L, clipsAfter.single { it.id == fixture.activeClipId }.startMs)
        assertEquals(2_400L, clipsAfter.single { it.id == fixture.activeClipId }.endMs)

        // Own personal data and history of the deleted lexeme are removed; shared/other data stays.
        assertNull(database.userContentDao().content(fixture.sourceId))
        assertTrue(database.userContentDao().lexemeTags().none { it.lexemeId == fixture.sourceId })
        assertTrue(database.userContentDao().overrides().none { it.lexemeId == fixture.sourceId })
        assertTrue(database.reviewEventDao().eventsForLexeme(fixture.sourceId).isEmpty())
        assertNull(database.reviewStateDao().stateFor(fixture.sourceId))
        assertNull(
            scalarString("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${fixture.sourceId}"),
        )
        assertEquals(fixture.peerId, database.lexemeDao().findLexeme("ja", "生")?.lexemeId)
        assertEquals(
            "peer-note",
            database.userContentDao().content(fixture.peerId)?.note,
        )
        assertEquals("FORCE", scalarString("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${fixture.peerId}"))

        // Pending request survives with its source cleared.
        assertEquals(
            "生|NULL|ja",
            scalarString(
                "SELECT selectedText || '|' || COALESCE(CAST(lexemeId AS TEXT), 'NULL') || '|' || language " +
                    "FROM pending_pronunciations WHERE requestUuid = 'req-1'",
            ),
        )

        // Shared personal file and pack recording survive; the sole personal file is reclaimed.
        assertEquals(0, scalarLong("SELECT COUNT(*) FROM pronunciation_targets WHERE lexemeId = ${fixture.sourceId}"))
        assertEquals(
            1,
            scalarLong("SELECT COUNT(*) FROM pronunciation_links l JOIN pronunciation_targets t ON t.id = l.targetId WHERE t.lexemeId = ${fixture.peerId}"),
        )
        assertNotNull(scalarString("SELECT recordingUuid FROM pronunciation_recordings WHERE recordingUuid = 'rec-shared'"))
        assertNull(scalarString("SELECT recordingUuid FROM pronunciation_recordings WHERE recordingUuid = 'rec-sole'"))
        assertNotNull(scalarString("SELECT recordingUuid FROM pronunciation_recordings WHERE recordingUuid = 'rec-pack'"))
        assertTrue(File(root, "personal/shared.mp3").isFile)
        assertFalse(File(root, "personal/sole.mp3").exists())
        assertTrue(File(root, "packs/ja/gen-1/pack.mp3").isFile)
        assertTrue(File(root, "personal/unrelated.mp3").isFile)
    }

    @Test
    fun reassignAllToExistingPeerPreservesOccurrenceIdentityClipAndOtherHistories() = runBlocking {
        val fixture = seedSharedLibrary()
        // One affected occurrence carries independent contextual content that must survive.
        exec(
            "UPDATE occurrences SET contextualMeaning = ?, provenance = ? WHERE id = ?",
            "此句语境义",
            "GENERATED",
            fixture.activeFirstOccurrenceId,
        )
        val beforeOccurrences = database.lexemeDao().occurrences()
        val sourceOccurrences = beforeOccurrences.filter { it.lexemeId == fixture.sourceId }
        val beforeClips = database.practiceClipDao().clipsForTrack(fixture.track1Id) +
            database.practiceClipDao().clipsForTrack(fixture.track2Id)
        val beforeLines = dump("lyric_lines")
        val peerEvents = database.reviewEventDao().eventsForLexeme(fixture.peerId)
        val peerState = database.reviewStateDao().stateFor(fixture.peerId)
        val peerContent = database.userContentDao().content(fixture.peerId)
        val preview = (
            deletion.preview(fixture.sourceId) as LexemeDeletionPreviewOutcome.Ready
            ).preview
        val outcome = deletion.delete(
            LexemeDeletionRequest(
                preview = preview,
                linkPlan = LexemeDeletionLinkPlan.ReassignAll(fixture.peerId),
                successorLexemeId = fixture.peerId,
            ),
        ) as LexemeDeletionApplyOutcome.Deleted
        assertEquals(0, outcome.unlinkedOccurrences)
        assertEquals(4, outcome.reassignedOccurrences)
        assertEquals(fixture.peerId, outcome.successorLexemeId)
        assertTrue(outcome.defaultTransferred)
        assertEquals(1, outcome.reclaimedPersonalFiles)

        // Every occurrence keeps its ID, range, line, language and timing; only link/manual/gloss change.
        val afterOccurrences = database.lexemeDao().occurrences()
        assertTrue(afterOccurrences.none { it.lexemeId == fixture.sourceId })
        val moved = afterOccurrences.filter { it.occurrenceId in fixture.sourceOccurrenceIds }
        assertEquals(4, moved.size)
        moved.forEach { after ->
            val before = sourceOccurrences.single { it.occurrenceId == after.occurrenceId }
            val expectedContext = if (before.provenance == "GENERATED") before.contextualMeaning else null
            val expectedProvenance = if (before.provenance == "GENERATED") before.provenance else null
            assertEquals(
                before.copy(
                    lexemeId = fixture.peerId,
                    manuallyAssigned = true,
                    contextualMeaning = expectedContext,
                    provenance = expectedProvenance,
                ),
                after,
            )
        }
        val generated = moved.single { it.occurrenceId == fixture.activeFirstOccurrenceId }
        assertEquals("此句语境义", generated.contextualMeaning)
        assertEquals("GENERATED", generated.provenance)
        assertTrue(generated.manuallyAssigned)

        // Clips keep pointing at the same occurrence IDs and playable ranges.
        val afterClips = database.practiceClipDao().clipsForTrack(fixture.track1Id) +
            database.practiceClipDao().clipsForTrack(fixture.track2Id)
        assertEquals(beforeClips, afterClips)
        assertTrue(afterClips.all { it.occurrenceId in fixture.sourceOccurrenceIds })
        assertEquals(beforeLines, dump("lyric_lines"))

        // Deleted lexeme is gone; successor is default and keeps its own personal data and history.
        assertNull(database.lexemeDao().lexemeById(fixture.sourceId))
        assertEquals(1, database.lexemeDao().lexemeById(fixture.peerId)?.recognitionDefault)
        assertTrue(database.lexemeDao().recognitionDefaultViolations().isEmpty())
        assertEquals(peerEvents, database.reviewEventDao().eventsForLexeme(fixture.peerId))
        assertEquals(peerState, database.reviewStateDao().stateFor(fixture.peerId))
        assertEquals(peerContent, database.userContentDao().content(fixture.peerId))
        assertEquals(
            fixture.peerOwnOccurrenceId,
            afterOccurrences.single {
                it.occurrenceId == fixture.peerOwnOccurrenceId
            }.occurrenceId,
        )
        assertEquals(
            fixture.peerId,
            afterOccurrences.single {
                it.occurrenceId == fixture.peerOwnOccurrenceId
            }.lexemeId,
        )

        // Audio: shared and pack files remain, sole personal file is reclaimed, peer link stays.
        assertEquals("rec-shared", scalarString("SELECT recordingUuid FROM pronunciation_recordings WHERE recordingUuid = 'rec-shared'"))
        assertNull(scalarString("SELECT recordingUuid FROM pronunciation_recordings WHERE recordingUuid = 'rec-sole'"))
        assertEquals("rec-pack", scalarString("SELECT recordingUuid FROM pronunciation_recordings WHERE recordingUuid = 'rec-pack'"))
        assertEquals(1, scalarLong("SELECT COUNT(*) FROM pronunciation_links l JOIN pronunciation_targets t ON t.id = l.targetId WHERE t.lexemeId = ${fixture.peerId}"))
        assertTrue(File(root, "personal/shared.mp3").isFile)
        assertFalse(File(root, "personal/sole.mp3").exists())
        assertTrue(File(root, "packs/ja/gen-1/pack.mp3").isFile)
    }

    @Test
    fun stalePreviewIsRejectedWithoutWritingWhenAnyImpactChanges() = runBlocking {
        val fixture = seedSharedLibrary()
        val basePreview = (
            deletion.preview(fixture.sourceId) as LexemeDeletionPreviewOutcome.Ready
            ).preview
        val request = LexemeDeletionRequest(
            preview = basePreview,
            linkPlan = LexemeDeletionLinkPlan.ReassignAll(fixture.peerId),
            successorLexemeId = fixture.peerId,
        )

        // Adding a new occurrence to the source changes the impact list.
        val extraLineId = insertLine(
            trackId = fixture.track2Id,
            versionUuid = fixture.track2VersionUuid,
            lineOrder = 2,
            text = "夜の光",
            translation = null,
            lineKey = "ja|夜の光|2",
            startMs = 3_000L,
            endMs = 4_000L,
        )
        val extraOccurrence = database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = fixture.sourceId,
                    lyricLineId = extraLineId,
                    language = "ja",
                    surface = "夜",
                    utf16Start = 0,
                    utf16End = 1,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = 99L,
                ),
            ),
        ).single()
        val snapshotAfterExtra = snapshot()
        val staleExtra = deletion.delete(request)
        assertTrue(staleExtra is LexemeDeletionApplyOutcome.Stale)
        assertEquals(snapshotAfterExtra, snapshot())

        // Refresh, then change personal content after preview.
        val personalPreview = (
            deletion.preview(fixture.sourceId) as LexemeDeletionPreviewOutcome.Ready
            ).preview
        val userContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
        userContent.setNote(fixture.sourceId, "预览后改笔记")
        val snapshotAfterNote = snapshot()
        assertTrue(
            deletion.delete(
                LexemeDeletionRequest(personalPreview, LexemeDeletionLinkPlan.ReassignAll(fixture.peerId), fixture.peerId),
            ) is LexemeDeletionApplyOutcome.Stale,
        )
        assertEquals(snapshotAfterNote, snapshot())

        // Refresh, then remove the clip after preview.
        val clipPreview = (
            deletion.preview(fixture.sourceId) as LexemeDeletionPreviewOutcome.Ready
            ).preview
        database.practiceClipDao().deleteById(fixture.activeClipId)
        val snapshotAfterClip = snapshot()
        assertTrue(
            deletion.delete(
                LexemeDeletionRequest(clipPreview, LexemeDeletionLinkPlan.UnlinkAll, fixture.peerId),
            ) is LexemeDeletionApplyOutcome.Stale,
        )
        assertEquals(snapshotAfterClip, snapshot())

        // Refresh, then create another peer / transfer default; both invalidate the preview.
        val peerPreview = (
            deletion.preview(fixture.sourceId) as LexemeDeletionPreviewOutcome.Ready
            ).preview
        library.create(NewLexemeDraft(language = "ja", headword = "生", writtenReading = "しょう"))
        val snapshotAfterPeer = snapshot()
        assertTrue(
            deletion.delete(
                LexemeDeletionRequest(peerPreview, LexemeDeletionLinkPlan.ReassignAll(fixture.peerId), fixture.peerId),
            ) is LexemeDeletionApplyOutcome.Stale,
        )
        assertEquals(snapshotAfterPeer, snapshot())

        assertNotNull(extraOccurrence)
        assertTrue(database.lexemeDao().lexemeById(fixture.sourceId) != null)
    }

    @Test
    fun injectedFailureRollsBackEverythingAndRetrySucceeds() = runBlocking {
        val fixture = seedSharedLibrary()
        var fail = true
        val failingDeletion = RoomLexemeDeletionRepository(
            database = database,
            managedFileRoot = root,
            failureHook = { if (fail) error("injected failure") },
        )
        val before = snapshot()
        val preview = (
            deletion.preview(fixture.sourceId) as LexemeDeletionPreviewOutcome.Ready
            ).preview
        val request = LexemeDeletionRequest(
            preview = preview,
            linkPlan = LexemeDeletionLinkPlan.UnlinkAll,
            successorLexemeId = fixture.peerId,
        )
        val failed = failingDeletion.delete(request)
        assertTrue(failed is LexemeDeletionApplyOutcome.Failed)
        assertEquals(before, snapshot())
        assertTrue(File(root, "personal/sole.mp3").isFile)
        assertTrue(File(root, "personal/shared.mp3").isFile)
        assertEquals(1, database.lexemeDao().lexemeById(fixture.peerId)?.let { 1 } ?: 0)
        assertNull(database.lexemeDao().lexemeById(fixture.peerId)?.recognitionDefault)
        assertEquals(1, database.lexemeDao().lexemeById(fixture.sourceId)?.recognitionDefault)

        fail = false
        val retried = failingDeletion.delete(request)
        assertTrue(retried is LexemeDeletionApplyOutcome.Deleted)
        assertNull(database.lexemeDao().lexemeById(fixture.sourceId))
        assertEquals(1, database.lexemeDao().lexemeById(fixture.peerId)?.recognitionDefault)
        assertFalse(File(root, "personal/sole.mp3").exists())
    }

    @Test
    fun soleMatchUnlinkSurvivesReopenAndBackupRestoreRoundTrips() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "t09-sole-source-$suffix.db"
        val targetName = "t09-sole-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        var sourceDb = openDatabase(sourceName)
        val sourceRoot = File(context.cacheDir, "t09-sole-root-$suffix").apply { mkdirs() }
        val soleLibrary = RoomLexemeLibraryRepository(
            database = sourceDb,
            now = { 10L },
            newExternalUuid = { "t09-sole-uuid-${suffix}" },
        )
        val sourceDeletion = RoomLexemeDeletionRepository(sourceDb, managedFileRoot = sourceRoot)
        val soleTrackId = seedSimpleTrack(sourceDb, "t09-sole-song-$suffix", "残って待つ")
        val soleVersion = requireNotNull(sourceDb.trackDao().activeVersionUuidFor(soleTrackId))
        sourceDb.trackDao().insertLyricLinesForVersion(
            soleTrackId,
            soleVersion,
            listOf(lineFor(soleTrackId, soleVersion, 1, "残って待つ", "ja|残って待つ|1", 1_000L, 3_000L)),
        )
        val soleLine = sourceDb.lexemeDao().lyricLinesForVersion(soleTrackId, soleVersion).single()
        val sole = soleLibrary.create(
            NewLexemeDraft(
                language = "ja",
                headword = "残って",
                meaning = "留下（て形）",
                writtenReading = "のこって",
                includeInStudyScope = true,
            ),
        ) as LexemeCreationOutcome.Created
        assertEquals(1, sole.recognitionDefault)
        val start = soleLine.normalizedText.indexOf("残って")
        val soleOccurrenceId = sourceDb.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = sole.lexemeId,
                    lyricLineId = soleLine.lyricLineId,
                    language = "ja",
                    surface = "残って",
                    utf16Start = start,
                    utf16End = start + 3,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = 5L,
                ),
            ),
        ).single()
        val otherTrackId = seedSimpleTrack(sourceDb, "t09-other-song-$suffix", "残る光")
        val otherVersion = requireNotNull(sourceDb.trackDao().activeVersionUuidFor(otherTrackId))
        sourceDb.trackDao().insertLyricLinesForVersion(
            otherTrackId,
            otherVersion,
            listOf(lineFor(otherTrackId, otherVersion, 1, "残る光", "ja|残る光|1", 1_000L, 2_000L)),
        )
        val otherLine = sourceDb.lexemeDao().lyricLinesForVersion(otherTrackId, otherVersion).single()
        val other = sourceDb.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "t09-other-lexeme-$suffix",
                language = "ja",
                normalizedForm = "残る",
                displayForm = "残る",
                partOfSpeech = "動詞",
                ipa = null,
                reading = "のこる",
                baseMeaning = "留下；残留",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 6L,
                recognitionDefault = 1,
            ),
        )
        val otherOccurrenceId = sourceDb.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = other,
                    lyricLineId = otherLine.lyricLineId,
                    language = "ja",
                    surface = "残る",
                    utf16Start = 0,
                    utf16End = 2,
                    contextualMeaning = "留下；残留",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 6L,
                ),
            ),
        ).single()
        val clipId = sourceDb.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "t09-sole-clip-$suffix",
                trackId = soleTrackId,
                sourceVersionUuid = soleVersion,
                lyricLineId = soleLine.lyricLineId,
                lineKey = soleLine.lineKey,
                lineOrder = 1,
                contextText = soleLine.normalizedText,
                occurrenceId = soleOccurrenceId,
                utf16Start = start,
                utf16End = start + 3,
                selectedText = "残って",
                name = "残って片段",
                startMs = 1_500L,
                endMs = 2_600L,
                source = PRACTICE_CLIP_SOURCE_SONG,
                estimated = false,
                createdAt = 7L,
            ),
        )
        // Personal file, target/link and pending request for the sole match.
        val sourceDbFile = File(sourceRoot, "personal/sole-match.mp3")
        sourceDbFile.parentFile?.mkdirs()
        sourceDbFile.writeBytes(byteArrayOf(1, 2, 3))
        execOn(
            sourceDb,
            "INSERT INTO pronunciation_recordings (recordingUuid, packUuid, sourceId, normalizedForm, readingKey, label, sourceOrder, contentSha256, byteSize, durationMs, relativePath) VALUES ('sole-rec', NULL, NULL, '残って', 'のこって', '我的读音', 0, 'sha', 3, 800, 'personal/sole-match.mp3')",
        )
        execOn(
            sourceDb,
            "INSERT INTO pronunciation_targets (lexemeId, dictionarySource, language, normalizedForm, displayForm, flagged, readingNote) VALUES (${sole.lexemeId}, NULL, 'ja', '残って', '残って', 0, NULL)",
        )
        val targetId = queryLongOn(sourceDb, "SELECT id FROM pronunciation_targets WHERE lexemeId = ${sole.lexemeId}")
        execOn(
            sourceDb,
            "INSERT INTO pronunciation_links (targetId, recordingUuid, kind, customLabel, sortOrder, preferred) VALUES ($targetId, 'sole-rec', 'PERSONAL', NULL, 0, 1)",
        )
        execOn(
            sourceDb,
            "INSERT INTO pending_pronunciations (requestUuid, language, selectedText, lexemeId, trackExternalUuid, versionUuid, lineKey, contextText, createdAt) VALUES ('sole-req', 'ja', '残って', ${sole.lexemeId}, 't09-sole-song-$suffix', '$soleVersion', '${soleLine.lineKey}', '${soleLine.normalizedText}', 8)",
        )
        val preview = (
            sourceDeletion.preview(sole.lexemeId) as LexemeDeletionPreviewOutcome.Ready
            ).preview
        assertFalse(preview.requiresSuccessor)
        assertTrue(preview.peers.isEmpty())
        val deleted = sourceDeletion.delete(
            LexemeDeletionRequest(
                preview = preview,
                linkPlan = LexemeDeletionLinkPlan.UnlinkAll,
                successorLexemeId = null,
            ),
        ) as LexemeDeletionApplyOutcome.Deleted
        assertEquals(1, deleted.unlinkedOccurrences)
        assertEquals(1, deleted.reclaimedPersonalFiles)
        assertNull(sourceDb.lexemeDao().lexemeById(sole.lexemeId))
        assertTrue(sourceDb.lexemeDao().lexemesForHeadword("ja", "残って").isEmpty())
        assertEquals(0, queryLongOn(sourceDb, "SELECT COUNT(*) FROM occurrences WHERE lexemeId = ${sole.lexemeId}"))
        assertTrue(sourceDb.lexemeDao().recognitionDefaultViolations().isEmpty())
        assertEquals("残って待つ", sourceDb.lexemeDao().lyricLinesForVersion(soleTrackId, soleVersion).single().normalizedText)
        val clipAfter = sourceDb.practiceClipDao().clipsForTrack(soleTrackId).single()
        assertEquals(clipId, clipAfter.id)
        assertNull(clipAfter.occurrenceId)
        assertEquals(1_500L, clipAfter.startMs)
        assertEquals(2_600L, clipAfter.endMs)
        assertEquals("残って", clipAfter.selectedText)
        assertEquals(
            "残って|NULL",
            queryStringOn(sourceDb, "SELECT selectedText || '|' || COALESCE(CAST(lexemeId AS TEXT), 'NULL') FROM pending_pronunciations WHERE requestUuid = 'sole-req'"),
        )
        assertFalse(sourceDbFile.exists())
        // Unrelated lexeme, occurrence and history survive.
        assertEquals(other, sourceDb.lexemeDao().lexemeById(other)?.lexemeId)
        assertEquals(
            otherOccurrenceId,
            sourceDb.lexemeDao().occurrencesForLine(otherLine.lyricLineId).single().occurrenceId,
        )

        // Reopen the source database: deletion and retained data persist.
        sourceDb.close()
        sourceDb = openDatabase(sourceName)
        assertNull(sourceDb.lexemeDao().lexemeById(sole.lexemeId))
        assertNull(sourceDb.practiceClipDao().clipsForTrack(soleTrackId).single().occurrenceId)
        assertEquals(other, sourceDb.lexemeDao().lexemeById(other)?.lexemeId)
        assertEquals(emptyList<Any>(), sourceDb.lexemeDao().recognitionDefaultViolations())

        // Export after deletion and restore onto a target with existing unrelated data.
        val packageBytes = assembleFor(sourceDb, "t09-sole-backup").packageText.toByteArray(Charsets.UTF_8)
        sourceDb.close()
        val targetDb = openDatabase(targetName)
        val targetExisting = targetDb.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "t09-target-existing-$suffix",
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                partOfSpeech = "verb",
                ipa = "/ˈlɪŋɡər/",
                reading = null,
                baseMeaning = "逗留",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1L,
                recognitionDefault = 1,
            ),
        )
        val service = DefaultMigrationImportService(
            targetDb.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val read = service.preview { ByteArrayInputStream(packageBytes) } as? MigrationImportRead.Ready
            ?: throw AssertionError("v4 backup preview rejected")
        assertFalse(read.preview.isBlocked)
        service.confirm(
            MigrationImportPrepared(read) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.MERGE,
        )
        assertNull(targetDb.lexemeDao().findByExternalUuid(sole.externalUuid))
        assertTrue(targetDb.lexemeDao().lexemesForHeadword("ja", "残って").isEmpty())
        val restoredOther = targetDb.lexemeDao().findByExternalUuid("t09-other-lexeme-$suffix")
        assertEquals("残る", restoredOther?.normalizedForm)
        assertEquals("のこる", restoredOther?.reading)
        assertEquals("留下；残留", restoredOther?.baseMeaning)
        assertEquals(1, restoredOther?.recognitionDefault)
        assertNotNull(targetDb.lexemeDao().findByExternalUuid("t09-target-existing-$suffix"))
        val restoredOtherTrack = requireNotNull(targetDb.trackDao().findByExternalUuid("t09-other-song-$suffix"))
        val restoredOtherOccurrence = targetDb.lexemeDao().occurrencesForLine(
            targetDb.lexemeDao().lyricLinesForVersion(
                restoredOtherTrack.trackId,
                requireNotNull(targetDb.trackDao().activeVersionUuidFor(restoredOtherTrack.trackId)),
            ).single().lyricLineId,
        ).single()
        assertEquals(restoredOther?.lexemeId, restoredOtherOccurrence.lexemeId)
        val restoredTrack = requireNotNull(targetDb.trackDao().findByExternalUuid("t09-sole-song-$suffix"))
        val restoredClip = targetDb.practiceClipDao().clipsForTrack(restoredTrack.trackId).single()
        assertEquals("残って片段", restoredClip.name)
        assertNull(restoredClip.occurrenceId)
        assertEquals(1_500L, restoredClip.startMs)
        assertEquals(2_600L, restoredClip.endMs)
        assertTrue(targetDb.lexemeDao().recognitionDefaultViolations().isEmpty())
        assertNotNull(targetDb.lexemeDao().lexemeById(targetExisting))
        targetDb.close()
        cleanups += { deleteDatabase(sourceName) }
        cleanups += { deleteDatabase(targetName) }
        cleanups += { sourceRoot.deleteRecursively() }
    }

    // --- seeded shared library fixture -------------------------------------

    private data class Fixture(
        val track1Id: Long,
        val track1VersionUuid: String,
        val track1InactiveVersionUuid: String,
        val track2Id: Long,
        val track2VersionUuid: String,
        val track3Id: Long,
        val track3VersionUuid: String,
        val sourceId: Long,
        val sourceExternalUuid: String,
        val peerId: Long,
        val peerExternalUuid: String,
        val extractedLexemeId: Long,
        val activeFirstOccurrenceId: Long,
        val activeSecondOccurrenceId: Long,
        val inactiveOccurrenceId: Long,
        val track2OccurrenceId: Long,
        val peerOwnOccurrenceId: Long,
        val activeClipId: Long,
        val secondClipId: Long,
    ) {
        val sourceOccurrenceIds: Set<Long> = setOf(
            activeFirstOccurrenceId,
            activeSecondOccurrenceId,
            inactiveOccurrenceId,
            track2OccurrenceId,
        )
    }

    private suspend fun seedSharedLibrary(): Fixture {
        // Song 1: active version with two 生 in one line + one inactive older version.
        val track1Id = seedSimpleTrack(database, "t09-song-1", "夕暮れの駅")
        val activeVersion = requireNotNull(database.trackDao().activeVersionUuidFor(track1Id))
        database.lyricVersionDao().rename(track1Id, activeVersion, "主歌词")
        val activeLineText = "生の音に、生を感じる"
        val activeLineId = insertLine(
            trackId = track1Id,
            versionUuid = activeVersion,
            lineOrder = 1,
            text = activeLineText,
            translation = "从真实的声音里，感受生命。",
            lineKey = "ja|$activeLineText|1",
            startMs = 1_000L,
            endMs = 3_000L,
        )
        val inactiveVersion = database.lyricVersionDao().createVersion(
            trackId = track1Id,
            displayName = "旧版",
            primaryLanguage = "ja",
            createdAt = 50L,
        ).versionUuid
        val inactiveText = "生を見る"
        val inactiveLineId = insertLine(
            trackId = track1Id,
            versionUuid = inactiveVersion,
            lineOrder = 1,
            text = inactiveText,
            translation = "看见生命",
            lineKey = "ja|$inactiveText|1",
            startMs = 5_000L,
            endMs = 7_000L,
        )

        // Song 2: another active version with an occurrence.
        val track2Id = seedSimpleTrack(database, "t09-song-2", "青い夜")
        val track2Version = requireNotNull(database.trackDao().activeVersionUuidFor(track2Id))
        database.lyricVersionDao().rename(track2Id, track2Version, "第二版")
        val track2LineText = "生の光"
        val track2LineId = insertLine(
            trackId = track2Id,
            versionUuid = track2Version,
            lineOrder = 1,
            text = track2LineText,
            translation = null,
            lineKey = "ja|$track2LineText|1",
            startMs = 1_000L,
            endMs = 2_000L,
        )

        // Song 3: peer's own occurrence that must never be touched or moved.
        val track3Id = seedSimpleTrack(database, "t09-song-3", "別の歌")
        val track3Version = requireNotNull(database.trackDao().activeVersionUuidFor(track3Id))
        val track3LineText = "生の夢"
        val track3LineId = insertLine(
            trackId = track3Id,
            versionUuid = track3Version,
            lineOrder = 1,
            text = track3LineText,
            translation = null,
            lineKey = "ja|$track3LineText|1",
            startMs = 1_000L,
            endMs = 2_000L,
        )

        val source = library.create(
            NewLexemeDraft(
                language = "ja",
                headword = "生",
                meaning = "生的；未经加工的",
                writtenReading = "なま",
                includeInStudyScope = true,
            ),
        ) as LexemeCreationOutcome.Created
        val peer = library.create(
            NewLexemeDraft(
                language = "ja",
                headword = "生",
                meaning = "生命；人生",
                writtenReading = "せい",
                includeInStudyScope = true,
            ),
        ) as LexemeCreationOutcome.Created
        val extractedLexemeId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "t09-extracted-${System.nanoTime()}",
                language = "ja",
                normalizedForm = "声",
                displayForm = "声",
                partOfSpeech = "名词",
                ipa = null,
                reading = "こえ",
                baseMeaning = "声音",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 20L,
                recognitionDefault = 1,
                learnerCreated = false,
            ),
        )
        val ids = database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = source.lexemeId,
                    lyricLineId = activeLineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = 0,
                    utf16End = 1,
                    contextualMeaning = "生的；未经加工的",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 21L,
                    manuallyAssigned = false,
                ),
                OccurrenceEntity(
                    lexemeId = source.lexemeId,
                    lyricLineId = activeLineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = 5,
                    utf16End = 6,
                    contextualMeaning = "生的；未经加工的",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 21L,
                    manuallyAssigned = true,
                ),
                OccurrenceEntity(
                    lexemeId = source.lexemeId,
                    lyricLineId = inactiveLineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = 0,
                    utf16End = 1,
                    contextualMeaning = "生的；未经加工的",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 22L,
                ),
                OccurrenceEntity(
                    lexemeId = source.lexemeId,
                    lyricLineId = track2LineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = 0,
                    utf16End = 1,
                    contextualMeaning = "生的；未经加工的",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 23L,
                ),
                OccurrenceEntity(
                    lexemeId = peer.lexemeId,
                    lyricLineId = track3LineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = 0,
                    utf16End = 1,
                    contextualMeaning = "生命；人生",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 24L,
                ),
            ),
        )
        val activeFirstOccurrenceId = ids[0]
        val activeSecondOccurrenceId = ids[1]
        val inactiveOccurrenceId = ids[2]
        val track2OccurrenceId = ids[3]
        val peerOwnOccurrenceId = ids[4]
        val activeClipId = database.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "t09-clip-active",
                trackId = track1Id,
                sourceVersionUuid = activeVersion,
                lyricLineId = activeLineId,
                lineKey = "ja|$activeLineText|1",
                lineOrder = 1,
                contextText = activeLineText,
                occurrenceId = activeSecondOccurrenceId,
                utf16Start = 5,
                utf16End = 6,
                selectedText = "生",
                name = "第二处 生",
                startMs = 1_200L,
                endMs = 2_400L,
                source = PRACTICE_CLIP_SOURCE_SONG,
                estimated = false,
                createdAt = 30L,
            ),
        )
        val secondClipId = database.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "t09-clip-song2",
                trackId = track2Id,
                sourceVersionUuid = track2Version,
                lyricLineId = track2LineId,
                lineKey = "ja|$track2LineText|1",
                lineOrder = 1,
                contextText = track2LineText,
                occurrenceId = track2OccurrenceId,
                utf16Start = 0,
                utf16End = 1,
                selectedText = "生",
                name = "第二首歌 生",
                startMs = 1_300L,
                endMs = 2_200L,
                source = PRACTICE_CLIP_SOURCE_SONG,
                estimated = false,
                createdAt = 31L,
            ),
        )

        // Personal data + history + preference for source and peer.
        val userContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
        userContent.setNote(source.lexemeId, "第一处笔记")
        userContent.setFamiliarity(source.lexemeId, Familiarity.LEARNING)
        userContent.setHidden(source.lexemeId, true)
        userContent.addTag(source.lexemeId, "jlpt")
        userContent.setOverride(source.lexemeId, UserOverrideField.MEANING, "纠正释义")
        userContent.setNote(peer.lexemeId, "peer-note")
        database.studyScopeDao().upsertPreference(source.lexemeId, "FORCE")
        database.studyScopeDao().upsertPreference(peer.lexemeId, "FORCE")
        recordHistory(source.lexemeId, ReviewRating.KNOW, 100L, "t09-event-src-1")
        recordHistory(source.lexemeId, ReviewRating.KNOW, 200L, "t09-event-src-2")
        recordHistory(peer.lexemeId, ReviewRating.FUZZY, 300L, "t09-event-peer")
        recordHistory(extractedLexemeId, ReviewRating.KNOW, 400L, "t09-event-extracted")

        // Audio: pack + shared personal + sole personal links.
        database.pronunciationPackDao().insertPack(
            PronunciationPackEntity(
                packUuid = "pack-1",
                language = "ja",
                packageId = "pkg-ja",
                version = "1.0",
                displayName = "日语基础包",
                enabled = true,
                priority = 0,
                generation = "gen-1",
            ),
        )
        database.pronunciationPackDao().insertRecordings(
            listOf(
                PronunciationRecordingEntity(
                    recordingUuid = "rec-pack",
                    packUuid = "pack-1",
                    sourceId = "pack-source-1",
                    normalizedForm = "生",
                    readingKey = "なま",
                    label = "标准发音",
                    sourceOrder = 0,
                    contentSha256 = "sha-pack",
                    byteSize = 3,
                    durationMs = 500L,
                    relativePath = "packs/ja/gen-1/pack.mp3",
                ),
                PronunciationRecordingEntity(
                    recordingUuid = "rec-shared",
                    packUuid = null,
                    sourceId = null,
                    normalizedForm = "生",
                    readingKey = "なま",
                    label = "分享录音",
                    sourceOrder = 0,
                    contentSha256 = "sha-shared",
                    byteSize = 3,
                    durationMs = 600L,
                    relativePath = "personal/shared.mp3",
                ),
                PronunciationRecordingEntity(
                    recordingUuid = "rec-sole",
                    packUuid = null,
                    sourceId = null,
                    normalizedForm = "生",
                    readingKey = "なま",
                    label = "独用录音",
                    sourceOrder = 1,
                    contentSha256 = "sha-sole",
                    byteSize = 3,
                    durationMs = 700L,
                    relativePath = "personal/sole.mp3",
                ),
            ),
        )
        exec(
            "INSERT INTO pronunciation_targets (lexemeId, dictionarySource, language, normalizedForm, displayForm, flagged, readingNote) " +
                "VALUES (?, NULL, 'ja', '生', '生', 1, 'nama')",
            source.lexemeId,
        )
        val sourceTargetId = scalarLong(
            "SELECT id FROM pronunciation_targets WHERE lexemeId = ${source.lexemeId}",
        )
        exec(
            "INSERT INTO pronunciation_targets (lexemeId, dictionarySource, language, normalizedForm, displayForm, flagged, readingNote) " +
                "VALUES (?, NULL, 'ja', '生', '生', 0, NULL)",
            peer.lexemeId,
        )
        val peerTargetId = scalarLong(
            "SELECT id FROM pronunciation_targets WHERE lexemeId = ${peer.lexemeId}",
        )
        insertLink(sourceTargetId, "rec-shared", "PERSONAL", "我选的", 0, 1)
        insertLink(sourceTargetId, "rec-sole", "PERSONAL", null, 1, null)
        insertLink(sourceTargetId, "rec-pack", "AUTO_STAR", null, 2, null)
        insertLink(peerTargetId, "rec-shared", "PERSONAL", "同行共享", 0, 1)
        exec(
            "INSERT INTO pending_pronunciations (requestUuid, language, selectedText, lexemeId, " +
                "trackExternalUuid, versionUuid, lineKey, contextText, createdAt) " +
                "VALUES ('req-1', 'ja', '生', ?, 't09-song-1', ?, ?, ?, 500)",
            source.lexemeId,
            activeVersion,
            "ja|$activeLineText|1",
            activeLineText,
        )
        // Managed files and an unrelated personal file that must never be removed.
        File(root, "personal/shared.mp3").apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(1, 1, 1)) }
        File(root, "personal/sole.mp3").apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(2, 2, 2)) }
        File(root, "personal/unrelated.mp3").apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(3, 3, 3)) }
        File(root, "packs/ja/gen-1/pack.mp3").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(4, 4, 4))
        }
        return Fixture(
            track1Id = track1Id,
            track1VersionUuid = activeVersion,
            track1InactiveVersionUuid = inactiveVersion,
            track2Id = track2Id,
            track2VersionUuid = track2Version,
            track3Id = track3Id,
            track3VersionUuid = track3Version,
            sourceId = source.lexemeId,
            sourceExternalUuid = source.externalUuid,
            peerId = peer.lexemeId,
            peerExternalUuid = peer.externalUuid,
            extractedLexemeId = extractedLexemeId,
            activeFirstOccurrenceId = activeFirstOccurrenceId,
            activeSecondOccurrenceId = activeSecondOccurrenceId,
            inactiveOccurrenceId = inactiveOccurrenceId,
            track2OccurrenceId = track2OccurrenceId,
            peerOwnOccurrenceId = peerOwnOccurrenceId,
            activeClipId = activeClipId,
            secondClipId = secondClipId,
        )
    }

    private suspend fun seedSimpleTrack(
        db: LyricAutopsyDatabase,
        externalUuid: String,
        title: String,
    ): Long {
        val trackId = db.trackDao().insertTrack(
            TrackEntity(
                externalUuid = externalUuid,
                title = title,
                artist = "Fixture Artist",
                durationMs = 40_000L,
                primaryLanguage = "ja",
                isMixedLanguage = false,
                sourceFingerprint = "fp-$externalUuid",
                createdAt = 1_700_000_000_000L,
            ),
        )
        return trackId
    }

    private suspend fun insertLine(
        trackId: Long,
        versionUuid: String,
        lineOrder: Int,
        text: String,
        translation: String?,
        lineKey: String,
        startMs: Long,
        endMs: Long,
    ): Long {
        database.trackDao().insertLyricLinesForVersion(
            trackId,
            versionUuid,
            listOf(
                lineFor(
                    trackId = trackId,
                    versionUuid = versionUuid,
                    lineOrder = lineOrder,
                    text = text,
                    lineKey = lineKey,
                    startMs = startMs,
                    endMs = endMs,
                    translation = translation,
                ),
            ),
        )
        return database.lexemeDao().lyricLinesForVersion(trackId, versionUuid)
            .single { it.lineOrder == lineOrder }
            .lyricLineId
    }

    private fun lineFor(
        trackId: Long,
        versionUuid: String,
        lineOrder: Int,
        text: String,
        lineKey: String,
        startMs: Long,
        endMs: Long,
        translation: String? = null,
    ): LyricLineEntity = LyricLineEntity(
        trackId = trackId,
        versionUuid = versionUuid,
        lineOrder = lineOrder,
        rawStartTimeMs = startMs,
        rawEndTimeMs = null,
        rawLineNumber = lineOrder,
        rawText = "[00:01.00]$text",
        startTimeMs = startMs,
        endTimeMs = endMs,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "ja",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = lineKey,
        translationText = translation,
        translationRow = if (translation != null) lineOrder + 1 else null,
    )

    private suspend fun recordHistory(
        lexemeId: Long,
        rating: ReviewRating,
        at: Long,
        eventUuid: String,
    ) {
        database.reviewRecordingDao().record(
            event = ReviewEventEntity(
                externalUuid = eventUuid,
                lexemeId = lexemeId,
                initialRating = rating.storageKey,
                finalRating = rating.storageKey,
                wasRerated = false,
                detailOpened = true,
                occurredAt = at,
                responseTimeMs = null,
                schedulerVersion = "t09-test",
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

    private fun insertLink(
        targetId: Long,
        recordingUuid: String,
        kind: String,
        customLabel: String?,
        sortOrder: Int,
        preferred: Int?,
    ) {
        exec(
            "INSERT INTO pronunciation_links (targetId, recordingUuid, kind, customLabel, sortOrder, preferred) " +
                "VALUES (?, ?, ?, ?, ?, ?)",
            targetId,
            recordingUuid,
            kind,
            customLabel,
            sortOrder,
            preferred,
        )
    }

    private val snapshotTables = listOf(
        "tracks",
        "lyric_versions",
        "lyric_lines",
        "track_lyric_state",
        "lexemes",
        "occurrences",
        "practice_clips",
        "review_events",
        "review_states",
        "lexeme_study_preferences",
        "user_lexeme_content",
        "tags",
        "lexeme_tags",
        "user_overrides",
        "pronunciation_packs",
        "pronunciation_recordings",
        "pronunciation_targets",
        "pronunciation_links",
        "pending_pronunciations",
    )

    private fun snapshot(): Map<String, List<String>> =
        snapshotTables.associateWith { table -> dump(table) }

    private fun dump(table: String): List<String> {
        val rows = mutableListOf<String>()
        database.openHelper.readableDatabase.query("SELECT * FROM `$table` ORDER BY rowid ASC").use { cursor ->
            while (cursor.moveToNext()) {
                rows += (0 until cursor.columnCount).joinToString("|") { index ->
                    cursor.getString(index) ?: "<NULL>"
                }
            }
        }
        return rows
    }

    private fun exec(sql: String, vararg args: Any?) {
        database.openHelper.writableDatabase.execSQL(sql, args)
    }

    private fun scalarLong(sql: String): Long =
        database.openHelper.readableDatabase.query(sql).use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else -1L
        }

    private fun scalarString(sql: String): String? =
        database.openHelper.readableDatabase.query(sql).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }

    private fun execOn(db: LyricAutopsyDatabase, sql: String, vararg args: Any?) {
        db.openHelper.writableDatabase.execSQL(sql, args)
    }

    private fun queryLongOn(db: LyricAutopsyDatabase, sql: String): Long =
        db.openHelper.readableDatabase.query(sql).use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else -1L
        }

    private fun queryStringOn(db: LyricAutopsyDatabase, sql: String): String? =
        db.openHelper.readableDatabase.query(sql).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }

    private suspend fun assembleFor(
        db: LyricAutopsyDatabase,
        identity: String,
    ): MigrationPackageAssembly {
        val packager = MigrationAudioPackager(
            source = RoomMigrationAudioExportSource(db.migrationAudioExportDao()),
            reader = object : MigrationAudioReader {
                override fun displayName(locator: String): String? = null
                override fun byteSize(locator: String): Long? = null
                override fun open(locator: String): InputStream? = null
            },
        )
        val result = MigrationPackageAssembler(
            tracks = RoomMigrationTrackExportSource(db.migrationTrackExportDao()),
            lexemes = RoomMigrationLexemeExportSource(db.migrationLexemeExportDao()),
            userContent = RoomMigrationUserContentExportSource(db.migrationUserContentExportDao()),
            review = RoomMigrationReviewExportSource(db.migrationReviewExportDao()),
            grammar = RoomMigrationGrammarExportSource(db.migrationGrammarExportDao()),
            audio = packager,
            appIdentity = MigrationAppIdentity(identity, 1_140L),
            now = { 1_700_000_000_000L },
            practiceClips = RoomMigrationPracticeClipExportSource(
                db.migrationPracticeClipExportDao(),
            ),
            vocabulary = RoomMigrationVocabularyExportSource(
                db.migrationVocabularyExportDao(),
            ),
        ).assemble(MigrationMediaPolicy.METADATA_ONLY, includeDictionaries = true)
        return (result as? MigrationPackageAssemblyResult.Ready
            ?: throw AssertionError("device v4 export rejected: $result")).assembly
    }

    private fun openDatabase(name: String): LyricAutopsyDatabase {
        val db = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()
        cleanups += { runCatching { db.close() } }
        return db
    }

    private fun trackDatabases(vararg names: String) {
        for (name in names) cleanups += { deleteDatabase(name) }
    }

    private fun deleteDatabase(name: String) {
        val path = context.getDatabasePath(name)
        path.delete()
        File(path.path + "-wal").delete()
        File(path.path + "-shm").delete()
        File(path.path + "-journal").delete()
    }
}
