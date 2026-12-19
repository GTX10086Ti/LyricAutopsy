package com.lyricautopsy.app.lexicon

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.data.LanguagePackDao
import com.lyricautopsy.app.data.LanguagePackRepositoryImpl
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.LyricVersionEntity
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_SONG
import com.lyricautopsy.app.data.PendingLexemeExtractionEntity
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackPersistOutcome
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.data.VocabularyGroupEntity
import com.lyricautopsy.app.data.VocabularyMembershipEntity
import com.lyricautopsy.app.library.LyricVersionSwitchOutcome
import com.lyricautopsy.app.library.RoomLyricVersionManagementSource
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.study.RoomStudyEligibilityRepository
import com.lyricautopsy.app.study.SCOPE_FIXED_NOW
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import com.lyricautopsy.app.vocabulary.RoomVocabularyDictionaryImportRepository
import com.lyricautopsy.app.vocabulary.VocabularyColumnMapping
import com.lyricautopsy.app.vocabulary.VocabularyDictionaryApplyOutcome
import com.lyricautopsy.app.vocabulary.VocabularyImportConfiguration
import com.lyricautopsy.app.vocabulary.VocabularyImportDelimiter
import com.lyricautopsy.app.vocabulary.VocabularyImportUses
import com.lyricautopsy.app.vocabulary.VocabularyValidRow
import com.lyricautopsy.app.vocabulary.previewVocabularyImport
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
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
 * Ticket 20 at the real Room seam: confirm the Japanese replacement example,
 * preserve learner records/clips/lyrics, repeat without changes, apply several
 * Songs together, reject stale inputs and roll back a later-Song failure.
 */
@RunWith(AndroidJUnit4::class)
class ReextractionApplyRepositoryTest {
    private lateinit var databaseName: String
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var lexemeDao: LexemeDao
    private lateinit var trackDao: TrackDao
    private lateinit var packDao: LanguagePackDao
    private lateinit var service: LexemeExtractionService
    private lateinit var previewSource: RoomReextractionPreviewSource
    private lateinit var versionSource: RoomLyricVersionManagementSource
    private lateinit var userContentRepository: UserContentRepository

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun createDatabase() {
        databaseName = "ticket20-reextraction-${UUID.randomUUID()}.db"
        database = openDatabase()
        bindDatabase()
    }

    @After
    fun cleanUp() {
        if (::database.isInitialized) runCatching { database.close() }
        context.deleteDatabase(databaseName)
        val path = context.getDatabasePath(databaseName)
        File(path.path + "-wal").delete()
        File(path.path + "-shm").delete()
    }

    @Test
    fun japaneseExampleAppliesReplacementKeepsHistoryClipsScopeAndRepeatsNoChanges() = runBlocking {
        val song = importSong(
            listOf(
                spec("夜の空", "ja", startMs = 1_000L, endMs = 3_000L),
                spec("心臓の音", "ja", startMs = 14_000L, endMs = 17_000L, translation = "心脏的声音"),
                spec("夜の心", "ja", startMs = 18_000L, endMs = 20_000L),
            ),
        )
        service.finishInitialPass(song.trackId, song.versionUuid) as LexemeExtractionResult.Extracted
        val linesBefore = lexemeDao.lyricLinesForVersion(song.trackId, song.versionUuid)
        val byOrder = linesBefore.associateBy { it.lineOrder }
        val yoru = requireNotNull(lexemeDao.findLexeme("ja", "夜"))
        val sora = requireNotNull(lexemeDao.findLexeme("ja", "空"))
        val kokoro = requireNotNull(lexemeDao.findLexeme("ja", "心"))
        val line2Kokoro = lexemeDao.occurrencesForLine(byOrder.getValue(2).lyricLineId)
            .single { it.lexemeId == kokoro.lexemeId }
        val line3Kokoro = lexemeDao.occurrencesForLine(byOrder.getValue(3).lyricLineId)
            .single { it.lexemeId == kokoro.lexemeId }

        // Seeded Japanese groups: N5 and N4 selected, N2 not selected.
        database.vocabularyDao().insertGroup(VocabularyGroupEntity("ja", "n5", "N5", selected = true))
        database.vocabularyDao().insertGroup(VocabularyGroupEntity("ja", "n4", "N4", selected = true))
        database.vocabularyDao().insertGroup(VocabularyGroupEntity("ja", "n2", "N2", selected = false))
        database.vocabularyMembershipDao().insertMemberships(
            listOf(
                VocabularyMembershipEntity("ja", "n5", "夜"),
                VocabularyMembershipEntity("ja", "n5", "空"),
                VocabularyMembershipEntity("ja", "n4", "心"),
                VocabularyMembershipEntity("ja", "n2", "心臓"),
            ),
        )
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO vocabulary_language_state (language, scopeMode, dictionaryRevision) " +
                "VALUES ('ja', 'SELECTED', 0)",
        )

        // Learner history on 心 and two clips: only line two's clip is obsolete.
        userContentRepository.setNote(kokoro.lexemeId, "保留笔记")
        userContentRepository.addTag(kokoro.lexemeId, "重点")
        userContentRepository.setFamiliarity(kokoro.lexemeId, Familiarity.LEARNING)
        userContentRepository.setOverride(kokoro.lexemeId, UserOverrideField.MEANING, "我的内心")
        val reviewState = ReviewStateEntity(
            lexemeId = kokoro.lexemeId,
            lastRating = "FUZZY",
            lastReviewedAt = 100L,
            dueAt = 5_000L,
            reviewCount = 2,
            updatedAt = 100L,
        )
        database.reviewStateDao().upsertState(reviewState)
        database.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "clip-line2",
                trackId = song.trackId,
                sourceVersionUuid = song.versionUuid,
                lyricLineId = byOrder.getValue(2).lyricLineId,
                lineKey = byOrder.getValue(2).lineKey,
                lineOrder = 2,
                contextText = "心臓の音",
                occurrenceId = line2Kokoro.occurrenceId,
                utf16Start = 0,
                utf16End = 1,
                selectedText = "心",
                name = "心の音",
                startMs = 14_000L,
                endMs = 16_000L,
                source = PRACTICE_CLIP_SOURCE_SONG,
                estimated = false,
                createdAt = 10L,
            ),
        )
        database.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "clip-line3",
                trackId = song.trackId,
                sourceVersionUuid = song.versionUuid,
                lyricLineId = byOrder.getValue(3).lyricLineId,
                lineKey = byOrder.getValue(3).lineKey,
                lineOrder = 3,
                contextText = "夜の心",
                occurrenceId = line3Kokoro.occurrenceId,
                utf16Start = 2,
                utf16End = 3,
                selectedText = "心",
                name = "夜の心",
                startMs = 18_000L,
                endMs = 20_000L,
                source = PRACTICE_CLIP_SOURCE_SONG,
                estimated = false,
                createdAt = 11L,
            ),
        )
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "心臓,ja,名詞,心脏,,しんぞう\n",
            ),
        )

        val trackBefore = database.trackDao().trackFor(song.trackId)
        val mediaBefore = database.trackDao().mediaSourcesForTrack(song.trackId)
        val versionsBefore = database.lyricVersionDao().versionsForTrack(song.trackId)
        val clipsBefore = database.practiceClipDao().clipsForTrack(song.trackId).sortedBy { it.id }

        val preview = (previewSource.preview(song.trackId, song.versionUuid)
            as ReextractionPreviewOutcome.Ready).preview
        assertEquals(1, preview.replacements.size)
        assertEquals(1, preview.affectedClips.size)
        assertEquals(ReextractionChangeKind.REPLACEMENT, preview.replacements.single().kind)
        assertEquals("心", preview.replacements.single().before?.surface)
        assertEquals("心臓", preview.replacements.single().proposed?.surface)

        // Simulate an outstanding first-pass retry row: applying must consume it
        // in the same commit so a later retry cannot undo the accepted result.
        lexemeDao.insertPendingExtractions(
            listOf(PendingLexemeExtractionEntity(song.versionUuid, "ja")),
        )
        assertTrue(lexemeDao.hasPendingExtraction(song.versionUuid, "ja"))

        val applied = previewSource.apply(ReextractionBatchPreview(listOf(preview)))
        assertTrue("apply failed: $applied", applied is ReextractionApplyOutcome.Applied)
        applied as ReextractionApplyOutcome.Applied
        assertEquals(1, applied.songCount)
        assertEquals(1, applied.changeCount)
        assertEquals(1, applied.newLexemes)
        assertEquals(1, applied.affectedClipsDetached)
        assertFalse(lexemeDao.hasPendingExtraction(song.versionUuid, "ja"))
        val retry = service.finishInitialPass(song.trackId, song.versionUuid)
        assertTrue(retry is LexemeExtractionResult.NoPendingWork)

        // Four distinct Lexemes now occur in the active version; line three 心
        // keeps its occurrence identity, line two links to 心臓.
        val organ = requireNotNull(lexemeDao.findLexeme("ja", "心臓"))
        val linesAfter = lexemeDao.lyricLinesForVersion(song.trackId, song.versionUuid)
        val line2Occurrences = lexemeDao.occurrencesForLine(byOrder.getValue(2).lyricLineId)
        assertEquals(1, line2Occurrences.size)
        val organOccurrence = line2Occurrences.single()
        assertEquals(organ.lexemeId, organOccurrence.lexemeId)
        assertEquals("心臓", organOccurrence.surface)
        assertEquals(0, organOccurrence.utf16Start)
        assertEquals(2, organOccurrence.utf16End)
        assertTrue(lexemeDao.occurrences().none { it.occurrenceId == line2Kokoro.occurrenceId })
        val preservedKokoro = lexemeDao.occurrencesForLine(byOrder.getValue(3).lyricLineId)
            .single { it.lexemeId == kokoro.lexemeId }
        assertEquals(line3Kokoro.occurrenceId, preservedKokoro.occurrenceId)
        val activeLexemeIds = linesAfter
            .flatMap { lexemeDao.occurrencesForLine(it.lyricLineId) }
            .map { it.lexemeId }
            .toSet()
        assertEquals(4, activeLexemeIds.size)
        assertEquals(
            setOf(yoru.lexemeId, sora.lexemeId, kokoro.lexemeId, organ.lexemeId),
            activeLexemeIds,
        )

        // Three of the four are in the seeded N5 + N4 scope; 心臓 is N2 only.
        val trackScope = RoomStudyEligibilityRepository(database)
            .observeTrackScope(song.trackId, SCOPE_FIXED_NOW)
            .first()
        assertEquals(4, trackScope.totalLexemes)
        assertEquals(3, trackScope.inScopeLexemes)

        // 心 history, lexeme identity and learner records stay on 心.
        assertEquals(kokoro, lexemeDao.findLexeme("ja", "心"))
        assertEquals("保留笔记", database.userContentDao().content(kokoro.lexemeId)?.note)
        assertEquals(listOf("重点"), userContentRepository.observeTags(kokoro.lexemeId).first())
        assertEquals(
            "我的内心",
            userContentRepository.observeOverride(kokoro.lexemeId, UserOverrideField.MEANING).first(),
        )
        assertEquals(
            Familiarity.LEARNING.storageKey,
            database.userContentDao().content(kokoro.lexemeId)?.familiarity,
        )
        assertEquals(reviewState, database.reviewStateDao().stateFor(kokoro.lexemeId))

        // Only the obsolete clip pointer is detached; saved text, line link,
        // offsets and absolute times stay byte-for-byte.
        val clipsAfter = database.practiceClipDao().clipsForTrack(song.trackId).sortedBy { it.id }
        val line2ClipBefore = clipsBefore.single { it.externalUuid == "clip-line2" }
        val line2ClipAfter = clipsAfter.single { it.externalUuid == "clip-line2" }
        assertNull(line2ClipAfter.occurrenceId)
        assertEquals(line2ClipBefore.copy(occurrenceId = null), line2ClipAfter)
        assertEquals(
            clipsBefore.single { it.externalUuid == "clip-line3" },
            clipsAfter.single { it.externalUuid == "clip-line3" },
        )

        // Recording, lyric version, original lines, translations and timings survive.
        assertEquals(trackBefore, database.trackDao().trackFor(song.trackId))
        assertEquals(mediaBefore, database.trackDao().mediaSourcesForTrack(song.trackId))
        assertEquals(versionsBefore, database.lyricVersionDao().versionsForTrack(song.trackId))
        assertEquals(linesBefore, linesAfter)
        assertEquals("心脏的声音", linesAfter.single { it.lineOrder == 2 }.translationText)

        // Reopen the database and verify the new context and learner records.
        database.close()
        database = openDatabase()
        bindDatabase()
        val reopenedOrgan = requireNotNull(lexemeDao.findLexeme("ja", "心臓"))
        val reopenedLine2 = lexemeDao.lyricLinesForVersion(song.trackId, song.versionUuid)
            .single { it.lineOrder == 2 }
        assertEquals(
            reopenedOrgan.lexemeId,
            lexemeDao.occurrencesForLine(reopenedLine2.lyricLineId).single().lexemeId,
        )
        assertEquals(kokoro, lexemeDao.findLexeme("ja", "心"))
        assertEquals("保留笔记", database.userContentDao().content(kokoro.lexemeId)?.note)
        assertEquals(reviewState, database.reviewStateDao().stateFor(kokoro.lexemeId))
        assertEquals(
            line2ClipAfter,
            database.practiceClipDao().clipsForTrack(song.trackId)
                .single { it.externalUuid == "clip-line2" },
        )

        // Repeating the pass reports no further changes and writes nothing.
        val repeat = (previewSource.preview(song.trackId, song.versionUuid)
            as ReextractionPreviewOutcome.Ready).preview
        assertTrue(repeat.changes.isEmpty())
        assertTrue(repeat.affectedClips.isEmpty())
        val occurrencesAfterApply = lexemeDao.occurrences()
        val repeatApply = previewSource.apply(ReextractionBatchPreview(listOf(repeat)))
        assertTrue(repeatApply is ReextractionApplyOutcome.Applied)
        assertEquals(0, (repeatApply as ReextractionApplyOutcome.Applied).changeCount)
        assertEquals(occurrencesAfterApply, lexemeDao.occurrences())

        // A later dictionary lookup update changes lookup data only, never the
        // accepted occurrences or their lexeme identity.
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "心臓,ja,名詞,心脏；心,,しんぞう\n",
            ),
        )
        assertEquals(occurrencesAfterApply, lexemeDao.occurrences())
        assertEquals(organ, lexemeDao.findLexeme("ja", "心臓"))
        val afterLookup = (previewSource.preview(song.trackId, song.versionUuid)
            as ReextractionPreviewOutcome.Ready).preview
        assertTrue(afterLookup.changes.isEmpty())
    }

    @Test
    fun multipleSongsApplyTogetherAndReuseTheNewLexeme() = runBlocking {
        val songOne = importSong(listOf(spec("心臓の音", "ja", startMs = 14_000L, endMs = 17_000L)))
        val songTwo = importSong(listOf(spec("夜の心臓の音", "ja", startMs = 5_000L, endMs = 8_000L)))
        service.finishInitialPass(songOne.trackId, songOne.versionUuid)
            as LexemeExtractionResult.Extracted
        service.finishInitialPass(songTwo.trackId, songTwo.versionUuid)
            as LexemeExtractionResult.Extracted
        val kokoro = requireNotNull(lexemeDao.findLexeme("ja", "心"))
        val lineOne = lexemeDao.lyricLinesForVersion(songOne.trackId, songOne.versionUuid).single()
        val lineTwo = lexemeDao.lyricLinesForVersion(songTwo.trackId, songTwo.versionUuid).single()
        val songOneOccurrence = lexemeDao.occurrencesForLine(lineOne.lyricLineId)
            .single { it.lexemeId == kokoro.lexemeId }
        val songTwoOccurrence = lexemeDao.occurrencesForLine(lineTwo.lyricLineId)
            .single { it.lexemeId == kokoro.lexemeId }
        listOf(
            ClipSeed("clip-one", songOne, lineOne, songOneOccurrence, 20L),
            ClipSeed("clip-two", songTwo, lineTwo, songTwoOccurrence, 21L),
        ).forEach { seed ->
            database.practiceClipDao().insert(
                PracticeClipEntity(
                    externalUuid = seed.uuid,
                    trackId = seed.song.trackId,
                    sourceVersionUuid = seed.song.versionUuid,
                    lyricLineId = seed.line.lyricLineId,
                    lineKey = seed.line.lineKey,
                    lineOrder = seed.line.lineOrder,
                    contextText = seed.line.normalizedText,
                    occurrenceId = seed.occurrence.occurrenceId,
                    utf16Start = seed.occurrence.utf16Start,
                    utf16End = seed.occurrence.utf16End,
                    selectedText = seed.occurrence.surface,
                    name = seed.uuid,
                    startMs = seed.line.startTimeMs,
                    endMs = seed.line.endTimeMs,
                    source = PRACTICE_CLIP_SOURCE_SONG,
                    estimated = false,
                    createdAt = seed.createdAt,
                ),
            )
        }
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "心臓,ja,名詞,心脏,,しんぞう\n",
            ),
        )

        val batchOutcome = previewSource.previewSongs(listOf(songOne.trackId, songTwo.trackId))
        val batch = (batchOutcome as ReextractionBatchPreviewOutcome.Ready).batch
        assertEquals(2, batch.songCount)
        assertEquals(2, batch.replacements)
        assertEquals(2, batch.totalChanges)
        assertEquals(2, batch.affectedClips.size)

        val applied = previewSource.apply(batch)
        assertTrue("apply failed: $applied", applied is ReextractionApplyOutcome.Applied)
        applied as ReextractionApplyOutcome.Applied
        assertEquals(2, applied.songCount)
        assertEquals(2, applied.changeCount)
        // One shared 心臓 lexeme is created for both Songs.
        assertEquals(1, applied.newLexemes)
        assertEquals(2, applied.affectedClipsDetached)

        val organ = requireNotNull(lexemeDao.findLexeme("ja", "心臓"))
        val organOne = lexemeDao.occurrencesForLine(lineOne.lyricLineId).single()
        val organTwo = lexemeDao.occurrencesForLine(lineTwo.lyricLineId)
            .single { it.lexemeId == organ.lexemeId }
        assertEquals(organ.lexemeId, organOne.lexemeId)
        assertEquals("心臓", organOne.surface)
        assertEquals(0, organOne.utf16Start)
        assertEquals(2, organOne.utf16End)
        assertEquals(2, organTwo.utf16Start)
        assertEquals(4, organTwo.utf16End)
        assertTrue(lexemeDao.occurrences().none { it.lexemeId == kokoro.lexemeId })
        assertTrue(
            database.practiceClipDao().clipsForTrack(songOne.trackId).all { it.occurrenceId == null },
        )
        assertTrue(
            database.practiceClipDao().clipsForTrack(songTwo.trackId).all { it.occurrenceId == null },
        )

        val repeated = previewSource.previewSongs(listOf(songOne.trackId, songTwo.trackId))
        val repeatedBatch = (repeated as ReextractionBatchPreviewOutcome.Ready).batch
        assertTrue(repeatedBatch.songs.all { it.changes.isEmpty() })
        assertTrue(repeatedBatch.affectedClips.isEmpty())
    }

    @Test
    fun failureOnLaterSongRollsBackTheEntireConfirmedSet() = runBlocking {
        val songOne = importSong(listOf(spec("心臓の音", "ja", startMs = 14_000L, endMs = 17_000L)))
        val songTwo = importSong(listOf(spec("夜の心臓の音", "ja", startMs = 5_000L, endMs = 8_000L)))
        service.finishInitialPass(songOne.trackId, songOne.versionUuid)
            as LexemeExtractionResult.Extracted
        service.finishInitialPass(songTwo.trackId, songTwo.versionUuid)
            as LexemeExtractionResult.Extracted
        val kokoro = requireNotNull(lexemeDao.findLexeme("ja", "心"))
        val lineOne = lexemeDao.lyricLinesForVersion(songOne.trackId, songOne.versionUuid).single()
        val lineTwo = lexemeDao.lyricLinesForVersion(songTwo.trackId, songTwo.versionUuid).single()
        val occurrencesBefore = lexemeDao.occurrences()
        val clips = listOf(
            PracticeClipEntity(
                externalUuid = "clip-one",
                trackId = songOne.trackId,
                sourceVersionUuid = songOne.versionUuid,
                lyricLineId = lineOne.lyricLineId,
                lineKey = lineOne.lineKey,
                lineOrder = lineOne.lineOrder,
                contextText = lineOne.normalizedText,
                occurrenceId = occurrencesBefore.single { it.lyricLineId == lineOne.lyricLineId }.occurrenceId,
                utf16Start = 0,
                utf16End = 1,
                selectedText = "心",
                name = "clip-one",
                startMs = 14_000L,
                endMs = 16_000L,
                source = PRACTICE_CLIP_SOURCE_SONG,
                estimated = false,
                createdAt = 20L,
            ),
            PracticeClipEntity(
                externalUuid = "clip-two",
                trackId = songTwo.trackId,
                sourceVersionUuid = songTwo.versionUuid,
                lyricLineId = lineTwo.lyricLineId,
                lineKey = lineTwo.lineKey,
                lineOrder = lineTwo.lineOrder,
                contextText = lineTwo.normalizedText,
                occurrenceId = occurrencesBefore
                    .single { it.lyricLineId == lineTwo.lyricLineId && it.lexemeId == kokoro.lexemeId }
                    .occurrenceId,
                utf16Start = 2,
                utf16End = 3,
                selectedText = "心",
                name = "clip-two",
                startMs = 5_000L,
                endMs = 8_000L,
                source = PRACTICE_CLIP_SOURCE_SONG,
                estimated = false,
                createdAt = 21L,
            ),
        )
        clips.forEach { database.practiceClipDao().insert(it) }
        val clipsBefore = listOf(songOne.trackId, songTwo.trackId).flatMap {
            database.practiceClipDao().clipsForTrack(it)
        }.sortedBy { it.id }
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "心臓,ja,名詞,心脏,,しんぞう\n",
            ),
        )
        val batch = (previewSource.previewSongs(listOf(songOne.trackId, songTwo.trackId))
            as ReextractionBatchPreviewOutcome.Ready).batch
        val revisionBefore = lexemeDao.dictionaryRevisionFor("ja")
        previewSource.failureHook = { trackId ->
            if (trackId == songTwo.trackId) error("injected failure")
        }

        val applied = previewSource.apply(batch)

        assertTrue("expected failure: $applied", applied is ReextractionApplyOutcome.Failed)
        assertTrue((applied as ReextractionApplyOutcome.Failed).message.contains("未修改任何内容"))
        assertEquals(occurrencesBefore, lexemeDao.occurrences())
        assertNull(lexemeDao.findLexeme("ja", "心臓"))
        assertEquals(revisionBefore, lexemeDao.dictionaryRevisionFor("ja"))
        assertEquals(
            clipsBefore,
            listOf(songOne.trackId, songTwo.trackId).flatMap {
                database.practiceClipDao().clipsForTrack(it)
            }.sortedBy { it.id },
        )
    }

    @Test
    fun changedDictionaryRevisionAfterPreviewRequiresFreshPreview() = runBlocking {
        val song = importSong(listOf(spec("心臓の音", "ja", startMs = 14_000L, endMs = 17_000L)))
        service.finishInitialPass(song.trackId, song.versionUuid) as LexemeExtractionResult.Extracted
        val kokoro = requireNotNull(lexemeDao.findLexeme("ja", "心"))
        val line = lexemeDao.lyricLinesForVersion(song.trackId, song.versionUuid).single()
        val occurrence = lexemeDao.occurrencesForLine(line.lyricLineId).single()
        database.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "clip-one",
                trackId = song.trackId,
                sourceVersionUuid = song.versionUuid,
                lyricLineId = line.lyricLineId,
                lineKey = line.lineKey,
                lineOrder = line.lineOrder,
                contextText = line.normalizedText,
                occurrenceId = occurrence.occurrenceId,
                utf16Start = 0,
                utf16End = 1,
                selectedText = "心",
                name = "clip-one",
                startMs = 14_000L,
                endMs = 16_000L,
                source = PRACTICE_CLIP_SOURCE_SONG,
                estimated = false,
                createdAt = 20L,
            ),
        )
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "心臓,ja,名詞,心脏,,しんぞう\n",
            ),
        )
        val stalePreview = (previewSource.preview(song.trackId, song.versionUuid)
            as ReextractionPreviewOutcome.Ready).preview

        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "鼓膜,ja,名詞,鼓膜,,こまく\n",
            ),
        )
        val stale = previewSource.apply(ReextractionBatchPreview(listOf(stalePreview)))
        assertTrue("expected stale: $stale", stale is ReextractionApplyOutcome.Stale)
        assertTrue((stale as ReextractionApplyOutcome.Stale).message.contains("重新预览"))
        assertNotNull(lexemeDao.findLexeme("ja", "心"))
        assertEquals(kokoro, lexemeDao.findLexeme("ja", "心"))
        assertNull(lexemeDao.findLexeme("ja", "心臓"))
        assertEquals(occurrence, lexemeDao.occurrencesForLine(line.lyricLineId).single())
        assertNotNull(database.practiceClipDao().clipsForTrack(song.trackId).single().occurrenceId)

        val fresh = (previewSource.preview(song.trackId, song.versionUuid)
            as ReextractionPreviewOutcome.Ready).preview
        val applied = previewSource.apply(ReextractionBatchPreview(listOf(fresh)))
        assertTrue("fresh apply failed: $applied", applied is ReextractionApplyOutcome.Applied)
        assertNotNull(lexemeDao.findLexeme("ja", "心臓"))
    }

    @Test
    fun changedOriginalLineOrActiveVersionAfterPreviewRequiresFreshPreview() = runBlocking {
        val song = importSong(listOf(spec("心臓の音", "ja", startMs = 14_000L, endMs = 17_000L)))
        service.finishInitialPass(song.trackId, song.versionUuid) as LexemeExtractionResult.Extracted
        val line = lexemeDao.lyricLinesForVersion(song.trackId, song.versionUuid).single()
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "心臓,ja,名詞,心脏,,しんぞう\n",
            ),
        )
        val preview = (previewSource.preview(song.trackId, song.versionUuid)
            as ReextractionPreviewOutcome.Ready).preview
        val occurrencesBefore = lexemeDao.occurrences()

        // Changed original text after preview.
        database.openHelper.writableDatabase.execSQL(
            "UPDATE lyric_lines SET normalizedText = '心臓の歌' WHERE id = ?",
            arrayOf<Any>(line.lyricLineId),
        )
        val staleText = previewSource.apply(ReextractionBatchPreview(listOf(preview)))
        assertTrue("expected stale: $staleText", staleText is ReextractionApplyOutcome.Stale)
        assertEquals(occurrencesBefore, lexemeDao.occurrences())
        assertNull(lexemeDao.findLexeme("ja", "心臓"))

        // Restore the original line and switch the active version.
        database.openHelper.writableDatabase.execSQL(
            "UPDATE lyric_lines SET normalizedText = '心臓の音' WHERE id = ?",
            arrayOf<Any>(line.lyricLineId),
        )
        val freshPreview = (previewSource.preview(song.trackId, song.versionUuid)
            as ReextractionPreviewOutcome.Ready).preview
        val versionB = database.lyricVersionDao().createVersion(
            trackId = song.trackId,
            displayName = "Version B",
            fileName = "b.lrc",
            primaryLanguage = "ja",
            isMixedLanguage = false,
            createdAt = 2_000L,
        ).versionUuid
        trackDao.insertLyricLinesForVersion(
            song.trackId,
            versionB,
            listOf(lineEntity(song.trackId, versionB, 1, "鼓膜の音", "ja", 5_000L, 7_000L)),
        )
        assertEquals(
            LyricVersionSwitchOutcome.Switched(versionB, "Version B"),
            versionSource.switchVersion(song.trackId, song.versionUuid, versionB),
        )
        val staleVersion = previewSource.apply(ReextractionBatchPreview(listOf(freshPreview)))
        assertTrue("expected stale: $staleVersion", staleVersion is ReextractionApplyOutcome.Stale)
        assertEquals(occurrencesBefore, lexemeDao.occurrences())
        assertNull(lexemeDao.findLexeme("ja", "心臓"))
    }

    @Test
    fun changedAffectedClipLinkAfterPreviewRequiresFreshPreview() = runBlocking {
        val song = importSong(listOf(spec("心臓の音", "ja", startMs = 14_000L, endMs = 17_000L)))
        service.finishInitialPass(song.trackId, song.versionUuid) as LexemeExtractionResult.Extracted
        val line = lexemeDao.lyricLinesForVersion(song.trackId, song.versionUuid).single()
        val occurrence = lexemeDao.occurrencesForLine(line.lyricLineId).single()
        database.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "clip-one",
                trackId = song.trackId,
                sourceVersionUuid = song.versionUuid,
                lyricLineId = line.lyricLineId,
                lineKey = line.lineKey,
                lineOrder = line.lineOrder,
                contextText = line.normalizedText,
                occurrenceId = occurrence.occurrenceId,
                utf16Start = 0,
                utf16End = 1,
                selectedText = "心",
                name = "clip-one",
                startMs = 14_000L,
                endMs = 16_000L,
                source = PRACTICE_CLIP_SOURCE_SONG,
                estimated = false,
                createdAt = 20L,
            ),
        )
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "心臓,ja,名詞,心脏,,しんぞう\n",
            ),
        )
        val preview = (previewSource.preview(song.trackId, song.versionUuid)
            as ReextractionPreviewOutcome.Ready).preview
        assertEquals(1, preview.affectedClips.size)

        database.practiceClipDao().detachOccurrence(occurrence.occurrenceId)

        val stale = previewSource.apply(ReextractionBatchPreview(listOf(preview)))
        assertTrue("expected stale: $stale", stale is ReextractionApplyOutcome.Stale)
        assertEquals(occurrence, lexemeDao.occurrencesForLine(line.lyricLineId).single())
        assertNull(lexemeDao.findLexeme("ja", "心臓"))

        val fresh = (previewSource.preview(song.trackId, song.versionUuid)
            as ReextractionPreviewOutcome.Ready).preview
        assertTrue(fresh.affectedClips.isEmpty())
        val applied = previewSource.apply(ReextractionBatchPreview(listOf(fresh)))
        assertTrue("fresh apply failed: $applied", applied is ReextractionApplyOutcome.Applied)
        assertNotNull(lexemeDao.findLexeme("ja", "心臓"))
    }

    @Test
    fun unresolvedSpansAndSkippedLanguagesRemainUntouched() = runBlocking {
        val song = importSong(
            listOf(
                spec("心臓の音", "ja", startMs = 14_000L, endMs = 17_000L),
                spec("in the dark", "en", startMs = 20_000L, endMs = 23_000L),
                spec("안녕하세요", "ko", startMs = 24_000L, endMs = 26_000L),
            ),
        )
        service.finishInitialPass(song.trackId, song.versionUuid) as LexemeExtractionResult.Extracted
        val lines = lexemeDao.lyricLinesForVersion(song.trackId, song.versionUuid)
        val byOrder = lines.associateBy { it.lineOrder }
        val kokoro = requireNotNull(lexemeDao.findLexeme("ja", "心"))
        val englishPhrase = requireNotNull(lexemeDao.findLexeme("en", "in the dark"))
        val line2Occurrence = lexemeDao.occurrencesForLine(byOrder.getValue(2).lyricLineId).single()
        assertEquals(englishPhrase.lexemeId, line2Occurrence.lexemeId)
        // Seed a stored occurrence for the unsupported Korean line; it is not
        // part of any language pack and must stay exactly as stored.
        val koreanLexemeId = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = "fixture-ko",
                language = "ko",
                normalizedForm = "안녕",
                displayForm = "안녕",
                partOfSpeech = null,
                ipa = null,
                reading = null,
                baseMeaning = null,
                meaningSource = null,
                createdAt = 1L,
            ),
        )
        lexemeDao.insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = koreanLexemeId,
                    lyricLineId = byOrder.getValue(3).lyricLineId,
                    language = "ko",
                    surface = "안녕",
                    utf16Start = 0,
                    utf16End = 2,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = 1L,
                ),
            ),
        )
        val koreanOccurrence = lexemeDao.occurrencesForLine(byOrder.getValue(3).lyricLineId).single()
        database.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "clip-en",
                trackId = song.trackId,
                sourceVersionUuid = song.versionUuid,
                lyricLineId = byOrder.getValue(2).lyricLineId,
                lineKey = byOrder.getValue(2).lineKey,
                lineOrder = 2,
                contextText = "in the dark",
                occurrenceId = line2Occurrence.occurrenceId,
                utf16Start = 0,
                utf16End = 11,
                selectedText = "in the dark",
                name = "clip-en",
                startMs = 20_000L,
                endMs = 23_000L,
                source = PRACTICE_CLIP_SOURCE_SONG,
                estimated = false,
                createdAt = 20L,
            ),
        )
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "心臓,ja,名詞,心脏,,しんぞう\n" +
                    "dark,en,,黑暗,,\n" +
                    "in the,en,,在...,,\n",
            ),
        )

        val preview = (previewSource.preview(song.trackId, song.versionUuid)
            as ReextractionPreviewOutcome.Ready).preview
        assertEquals(1, preview.replacements.size)
        assertEquals("心臓", preview.replacements.single().proposed?.surface)
        assertTrue(preview.unresolved.isNotEmpty())
        assertTrue(preview.unavailableLanguages.any { it.languageTag == "ko" })

        val applied = previewSource.apply(ReextractionBatchPreview(listOf(preview)))
        assertTrue("apply failed: $applied", applied is ReextractionApplyOutcome.Applied)
        assertEquals(1, (applied as ReextractionApplyOutcome.Applied).changeCount)

        val organ = requireNotNull(lexemeDao.findLexeme("ja", "心臓"))
        assertEquals(
            organ.lexemeId,
            lexemeDao.occurrencesForLine(byOrder.getValue(1).lyricLineId).single().lexemeId,
        )
        // Unresolved English passage keeps its original occurrence and clip link.
        assertEquals(
            listOf(line2Occurrence),
            lexemeDao.occurrencesForLine(byOrder.getValue(2).lyricLineId),
        )
        assertNull(lexemeDao.findLexeme("en", "dark"))
        assertNull(lexemeDao.findLexeme("en", "in the"))
        assertEquals(
            line2Occurrence.occurrenceId,
            database.practiceClipDao().clipsForTrack(song.trackId)
                .single { it.externalUuid == "clip-en" }.occurrenceId,
        )
        // Unsupported Korean line stays exactly as stored.
        assertEquals(listOf(koreanOccurrence), lexemeDao.occurrencesForLine(byOrder.getValue(3).lyricLineId))
        assertEquals(kokoro, lexemeDao.findLexeme("ja", "心"))
    }

    private fun openDatabase(): LyricAutopsyDatabase =
        Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, databaseName)
            .allowMainThreadQueries()
            .build()

    private fun bindDatabase() {
        lexemeDao = database.lexemeDao()
        trackDao = database.trackDao()
        packDao = database.languagePackDao()
        service = LexemeExtractionService(
            lexemeDao = lexemeDao,
            languagePackRepository = LanguagePackRepositoryImpl(packDao),
            registry = LanguagePackRegistry(),
        )
        previewSource = RoomReextractionPreviewSource(
            database = database,
            languagePackRepository = LanguagePackRepositoryImpl(packDao),
            registry = LanguagePackRegistry(),
        )
        versionSource = RoomLyricVersionManagementSource(
            database.lyricVersionDao(),
            database.trackLyricStateDao(),
            database,
        )
        userContentRepository = UserContentRepositoryImpl(database.userContentDao(), lexemeDao)
    }

    private fun dictionaryRows(
        source: String,
        mapping: VocabularyColumnMapping = VocabularyColumnMapping(
            headword = 0,
            language = 1,
            partOfSpeech = 2,
            meaning = 3,
            ipa = 4,
            kana = 5,
        ),
        defaultLanguage: SupportedLanguage = SupportedLanguage.ENGLISH,
    ): List<VocabularyValidRow> {
        val preview = previewVocabularyImport(
            source,
            VocabularyImportConfiguration(
                delimiter = VocabularyImportDelimiter.CSV,
                hasHeaders = true,
                uses = VocabularyImportUses(dictionary = true, membership = false),
                mapping = mapping,
                defaultLanguage = defaultLanguage,
            ),
        )
        assertTrue("unexpected preview blockers: ${preview.blockers}", preview.blockers.isEmpty())
        assertTrue("unexpected rejected rows: ${preview.rejectedRows}", preview.rejectedRows.isEmpty())
        return preview.validRows
    }

    private suspend fun importDictionary(rows: List<VocabularyValidRow>) {
        val repository = RoomVocabularyDictionaryImportRepository(database)
        val plan = repository.plan(rows)
        val outcome = repository.apply(plan)
        assertTrue(
            "dictionary import failed: $outcome",
            outcome is VocabularyDictionaryApplyOutcome.Applied,
        )
    }

    private data class ImportedSong(
        val trackId: Long,
        val versionUuid: String,
    )

    private data class ClipSeed(
        val uuid: String,
        val song: ImportedSong,
        val line: LyricLineEntity,
        val occurrence: OccurrenceEntity,
        val createdAt: Long,
    )

    private data class LineSpec(
        val text: String,
        val language: String?,
        val startMs: Long,
        val endMs: Long,
        val translation: String? = null,
    )

    private fun spec(
        text: String,
        language: String?,
        startMs: Long,
        endMs: Long,
        translation: String? = null,
    ) = LineSpec(text, language, startMs, endMs, translation)

    private fun lineEntity(
        trackId: Long,
        versionUuid: String,
        order: Int,
        text: String,
        language: String?,
        startMs: Long,
        endMs: Long,
        translation: String? = null,
    ) = LyricLineEntity(
        trackId = trackId,
        versionUuid = versionUuid,
        lineOrder = order,
        rawStartTimeMs = startMs,
        rawEndTimeMs = endMs,
        rawLineNumber = order,
        rawText = text,
        startTimeMs = startMs,
        endTimeMs = endMs,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = language,
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        translationText = translation,
    )

    private suspend fun importSong(specs: List<LineSpec>): ImportedSong {
        val external = "ticket20-${UUID.randomUUID()}"
        val versionUuid = UUID.randomUUID().toString()
        val lines = specs.mapIndexed { index, spec ->
            lineEntity(
                trackId = 0L,
                versionUuid = versionUuid,
                order = index + 1,
                text = spec.text,
                language = spec.language,
                startMs = spec.startMs,
                endMs = spec.endMs,
                translation = spec.translation,
            )
        }
        val track = TrackEntity(
            externalUuid = external,
            title = "Ticket 20 fixture",
            artist = "Fixture Artist",
            durationMs = 40_000L,
            primaryLanguage = "ja",
            isMixedLanguage = false,
            sourceFingerprint = "fingerprint-$external",
            createdAt = 1_700_000_000_000L,
        )
        val media = MediaSourceEntity(
            trackId = 0L,
            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
            locator = "content://fixture/$external",
            healthState = MediaHealthState.HEALTHY.storageKey,
            permissionState = "PERSISTED",
            permissionDetail = null,
            createdAt = 1_700_000_000_000L,
        )
        val version = LyricVersionEntity(
            versionUuid = versionUuid,
            trackId = 0L,
            displayName = "原版.lrc",
            fileName = "v1.lrc",
            primaryLanguage = "ja",
            isMixedLanguage = false,
            splitRule = LYRIC_SPLIT_RULE_NONE,
            separator = null,
            contentFingerprint = null,
            createdAt = 1_700_000_000_000L,
        )
        val outcome = trackDao.persistIfAbsentWithSource(
            track = track,
            mediaSource = media,
            lyricLines = lines,
            version = version,
            sourceText = "source-$external",
        )
        val saved = outcome as TrackPersistOutcome.Saved
        return ImportedSong(saved.trackId, versionUuid)
    }
}
