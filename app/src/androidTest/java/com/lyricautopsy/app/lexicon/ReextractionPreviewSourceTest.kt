package com.lyricautopsy.app.lexicon

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.data.LanguagePackDao
import com.lyricautopsy.app.data.LanguagePackRepositoryImpl
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.LyricVersionEntity
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_SONG
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackPersistOutcome
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.library.LyricVersionSwitchOutcome
import com.lyricautopsy.app.library.RoomLyricVersionManagementSource
import com.lyricautopsy.app.model.SupportedLanguage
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 19 at the real Room seam: the preview compares the active version
 * against refreshed language data without writing. Cancelling, restarting and
 * switching away/back leave occurrences, annotations, clip links, learner
 * content and review schedules byte-for-byte unchanged.
 */
@RunWith(AndroidJUnit4::class)
class ReextractionPreviewSourceTest {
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
        databaseName = "ticket19-reextraction-${UUID.randomUUID()}.db"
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
    fun previewShowsOneReplacementAndOneAffectedClipWithoutWriting() = runBlocking {
        val song = importSong(
            listOf(
                spec("夜の空", "ja", startMs = 1_000L, endMs = 3_000L),
                spec("心臓の音", "ja", startMs = 14_000L, endMs = 17_000L),
                spec("夜の心", "ja", startMs = 18_000L, endMs = 20_000L),
            ),
        )
        service.finishInitialPass(song.trackId, song.versionUuid) as LexemeExtractionResult.Extracted
        val lines = lexemeDao.lyricLinesForVersion(song.trackId, song.versionUuid)
        val byOrder = lines.associateBy { it.lineOrder }
        val heart = requireNotNull(lexemeDao.findLexeme("ja", "心"))
        val line2Heart = lexemeDao.occurrencesForLine(byOrder.getValue(2).lyricLineId)
            .single { it.lexemeId == heart.lexemeId }
        val line3Heart = lexemeDao.occurrencesForLine(byOrder.getValue(3).lyricLineId)
            .single { it.lexemeId == heart.lexemeId }
        assertEquals("心", line2Heart.surface)
        assertEquals(0, line2Heart.utf16Start)
        assertEquals(1, line2Heart.utf16End)

        // Learner-owned content, schedule and two clips: only line two's clip is affected.
        userContentRepository.setNote(heart.lexemeId, "保留笔记")
        userContentRepository.addTag(heart.lexemeId, "重点")
        userContentRepository.setFamiliarity(heart.lexemeId, Familiarity.LEARNING)
        userContentRepository.setOverride(heart.lexemeId, UserOverrideField.MEANING, "我的内心")
        val reviewState = ReviewStateEntity(
            lexemeId = heart.lexemeId,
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
                occurrenceId = line2Heart.occurrenceId,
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
                occurrenceId = line3Heart.occurrenceId,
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
        val snapshotBefore = snapshot(song.trackId, heart.lexemeId)

        val outcome = previewSource.preview(song.trackId, song.versionUuid)
        val preview = (outcome as ReextractionPreviewOutcome.Ready).preview
        assertEquals("Ticket 19 fixture", preview.songTitle)
        assertEquals("原版.lrc", preview.versionName)
        assertEquals(song.versionUuid, preview.versionUuid)
        assertEquals(1, preview.replacements.size)
        assertTrue(preview.additions.isEmpty())
        assertTrue(preview.removals.isEmpty())
        assertTrue(preview.unresolved.isEmpty())
        assertEquals(1, preview.affectedClips.size)

        val change = preview.replacements.single()
        assertEquals(ReextractionChangeKind.REPLACEMENT, change.kind)
        assertEquals(2, change.lineOrder)
        assertEquals(14_000L, change.startTimeMs)
        assertEquals("心臓の音", change.originalText)
        assertEquals("心", change.before?.surface)
        assertEquals(0, change.before?.utf16Start)
        assertEquals(1, change.before?.utf16End)
        assertEquals("こころ", change.before?.reading)
        assertEquals(line2Heart.occurrenceId, change.before?.occurrenceId)
        assertEquals("心臓", change.proposed?.surface)
        assertEquals(0, change.proposed?.utf16Start)
        assertEquals(2, change.proposed?.utf16End)
        assertEquals("しんぞう", change.proposed?.reading)
        assertEquals("心脏", change.proposed?.meaning)
        assertEquals(RecognitionSource.IMPORTED, change.proposed?.source)
        assertEquals(listOf("clip-line2"), change.affectedClips.map { it.externalUuid })
        assertEquals("心の音", change.affectedClips.single().name)
        assertEquals(14_000L, change.affectedClips.single().startMs)
        assertEquals(16_000L, change.affectedClips.single().endMs)
        assertTrue("line three 心 stays unchanged", preview.changes.none { it.lineOrder == 3 })

        // The read-only preview writes nothing: old positions, new head, clips,
        // notes, tags, override and schedule are exactly as before.
        assertEquals(snapshotBefore, snapshot(song.trackId, heart.lexemeId))
        assertNull(lexemeDao.findLexeme("ja", "心臓"))
        assertEquals(2, lexemeDao.occurrences().count { it.lexemeId == heart.lexemeId })
        assertEquals(reviewState, database.reviewStateDao().stateFor(heart.lexemeId))
        assertEquals("保留笔记", database.userContentDao().content(heart.lexemeId)?.note)
        assertEquals(listOf("重点"), userContentRepository.observeTags(heart.lexemeId).first())
        assertEquals(
            "我的内心",
            userContentRepository.observeOverride(heart.lexemeId, UserOverrideField.MEANING).first(),
        )
        assertEquals(2, database.practiceClipDao().clipsForTrack(song.trackId).size)
        assertNotNull(database.practiceClipDao().clipsForTrack(song.trackId)
            .single { it.externalUuid == "clip-line2" }.occurrenceId)
    }

    @Test
    fun cancelRestartAndVersionSwitchLeaveEverythingIdentical() = runBlocking {
        val song = importSong(
            listOf(
                spec("夜の空", "ja", startMs = 1_000L, endMs = 3_000L),
                spec("心臓の音", "ja", startMs = 14_000L, endMs = 17_000L),
                spec("夜の心", "ja", startMs = 18_000L, endMs = 20_000L),
            ),
        )
        service.finishInitialPass(song.trackId, song.versionUuid) as LexemeExtractionResult.Extracted
        val lines = lexemeDao.lyricLinesForVersion(song.trackId, song.versionUuid)
        val line2 = lines.single { it.lineOrder == 2 }
        val heart = requireNotNull(lexemeDao.findLexeme("ja", "心"))
        val line2Heart = lexemeDao.occurrencesForLine(line2.lyricLineId)
            .single { it.lexemeId == heart.lexemeId }
        userContentRepository.setNote(heart.lexemeId, "保留笔记")
        userContentRepository.setFamiliarity(heart.lexemeId, Familiarity.LEARNING)
        val reviewState = ReviewStateEntity(
            lexemeId = heart.lexemeId,
            lastRating = "KNOW",
            lastReviewedAt = 200L,
            dueAt = 9_000L,
            reviewCount = 4,
            updatedAt = 200L,
        )
        database.reviewStateDao().upsertState(reviewState)
        database.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "clip-restart",
                trackId = song.trackId,
                sourceVersionUuid = song.versionUuid,
                lyricLineId = line2.lyricLineId,
                lineKey = line2.lineKey,
                lineOrder = 2,
                contextText = "心臓の音",
                occurrenceId = line2Heart.occurrenceId,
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
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "心臓,ja,名詞,心脏,,しんぞう\n",
            ),
        )
        val snapshotBefore = snapshot(song.trackId, heart.lexemeId)

        // Cancel: preview then abandon without any write.
        val first = previewSource.preview(song.trackId)
        assertTrue(first is ReextractionPreviewOutcome.Ready)
        assertEquals(snapshotBefore, snapshot(song.trackId, heart.lexemeId))

        // Restart: close and reopen the same database file, then preview again.
        database.close()
        database = openDatabase()
        bindDatabase()
        val afterRestart = previewSource.preview(song.trackId, song.versionUuid)
        assertTrue(afterRestart is ReextractionPreviewOutcome.Ready)
        assertEquals(snapshotBefore, snapshot(song.trackId, heart.lexemeId))
        assertEquals(reviewState, database.reviewStateDao().stateFor(heart.lexemeId))

        // Switch away to an inactive version and back: the preview only targets
        // the active version, and the stale request writes nothing.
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
            listOf(
                lineEntity(song.trackId, versionB, 1, "鼓膜の音", "ja", 5_000L, 7_000L),
            ),
        )
        assertEquals(
            LyricVersionSwitchOutcome.Switched(versionB, "Version B"),
            versionSource.switchVersion(song.trackId, song.versionUuid, versionB),
        )
        val stale = previewSource.preview(song.trackId, song.versionUuid)
        assertTrue(stale is ReextractionPreviewOutcome.Stale)
        assertEquals(snapshotBefore, snapshot(song.trackId, heart.lexemeId))
        val activeB = previewSource.preview(song.trackId)
        assertTrue(activeB is ReextractionPreviewOutcome.Ready)
        assertEquals(versionB, (activeB as ReextractionPreviewOutcome.Ready).preview.versionUuid)
        assertEquals("Version B", activeB.preview.versionName)
        assertEquals(snapshotBefore, snapshot(song.trackId, heart.lexemeId))

        assertEquals(
            LyricVersionSwitchOutcome.Switched(song.versionUuid, "原版.lrc"),
            versionSource.switchVersion(song.trackId, versionB, song.versionUuid),
        )
        val backOnA = previewSource.preview(song.trackId, song.versionUuid)
        val preview = (backOnA as ReextractionPreviewOutcome.Ready).preview
        assertEquals(song.versionUuid, preview.versionUuid)
        assertEquals(1, preview.replacements.size)
        assertEquals(listOf("clip-restart"), preview.affectedClips.map { it.externalUuid })
        assertEquals(snapshotBefore, snapshot(song.trackId, heart.lexemeId))
        assertNull(lexemeDao.findLexeme("ja", "心臓"))
    }

    @Test
    fun previewReportsNoChangesWhenVersionAlreadyHasImportedHead() = runBlocking {
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "心臓,ja,名詞,心脏,,しんぞう\n",
            ),
        )
        val song = importSong(
            listOf(
                spec("夜の空", "ja", startMs = 1_000L, endMs = 3_000L),
                spec("心臓の音", "ja", startMs = 14_000L, endMs = 17_000L),
                spec("夜の心", "ja", startMs = 18_000L, endMs = 20_000L),
            ),
        )
        service.finishInitialPass(song.trackId, song.versionUuid) as LexemeExtractionResult.Extracted
        val snapshotBefore = snapshot(song.trackId, requireNotNull(lexemeDao.findLexeme("ja", "心臓")).lexemeId)

        val outcome = previewSource.preview(song.trackId, song.versionUuid)
        val preview = (outcome as ReextractionPreviewOutcome.Ready).preview

        assertTrue(preview.changes.isEmpty())
        assertTrue(preview.unavailableLanguages.isEmpty())
        assertTrue(preview.affectedClips.isEmpty())
        assertEquals(
            snapshotBefore,
            snapshot(song.trackId, requireNotNull(lexemeDao.findLexeme("ja", "心臓")).lexemeId),
        )
    }

    private data class DbSnapshot(
        val occurrences: List<com.lyricautopsy.app.data.OccurrenceEntity>,
        val lexemes: List<com.lyricautopsy.app.data.LexemeEntity>,
        val clips: List<PracticeClipEntity>,
        val content: List<com.lyricautopsy.app.data.UserLexemeContentEntity>,
        val tags: List<com.lyricautopsy.app.data.UserTagExportRow>,
        val overrides: List<com.lyricautopsy.app.data.UserOverrideExportRow>,
        val reviewState: ReviewStateEntity?,
    )

    private suspend fun snapshot(trackId: Long, lexemeId: Long): DbSnapshot = DbSnapshot(
        occurrences = lexemeDao.occurrences(),
        lexemes = lexemeDao.lexemes(),
        clips = database.practiceClipDao().clipsForTrack(trackId).sortedBy { it.id },
        content = database.userContentDao().contents(),
        tags = database.userContentDao().exportTagRows(),
        overrides = database.userContentDao().exportOverrideRows(),
        reviewState = database.reviewStateDao().stateFor(lexemeId),
    )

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

    private data class LineSpec(
        val text: String,
        val language: String?,
        val startMs: Long,
        val endMs: Long,
    )

    private fun spec(
        text: String,
        language: String?,
        startMs: Long,
        endMs: Long,
    ) = LineSpec(text, language, startMs, endMs)

    private fun lineEntity(
        trackId: Long,
        versionUuid: String,
        order: Int,
        text: String,
        language: String?,
        startMs: Long,
        endMs: Long,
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
    )

    private suspend fun importSong(specs: List<LineSpec>): ImportedSong {
        val external = "ticket19-${System.nanoTime()}"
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
            )
        }
        val track = TrackEntity(
            externalUuid = external,
            title = "Ticket 19 fixture",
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
