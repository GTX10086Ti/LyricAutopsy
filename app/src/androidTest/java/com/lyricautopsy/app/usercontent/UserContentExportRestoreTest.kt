package com.lyricautopsy.app.usercontent

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LexemeWrite
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.UserContentDao
import com.lyricautopsy.app.data.UserOverrideField
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AC4 end to end on a real database: export the user layer to JSON, wipe the
 * user tables, restore the file, and compare. The source tables are snapshotted
 * around the whole round trip and must not move at all.
 */
@RunWith(AndroidJUnit4::class)
class UserContentExportRestoreTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var repository: UserContentRepository
    private lateinit var userContentDao: UserContentDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var trackDao: TrackDao

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        userContentDao = database.userContentDao()
        lexemeDao = database.lexemeDao()
        trackDao = database.trackDao()
        repository = UserContentRepositoryImpl(userContentDao, lexemeDao)
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun exportClearRestoreRoundTripKeepsUserContentAndSourceRows() = runBlocking {
        val line = seedLine("Every memory seems to linger in the dark.")
        val lingerId = seedLexeme("linger", LINGER_UUID, line, start = 22)
        val memoryId = seedLexeme("memory", MEMORY_UUID, line, start = 6)

        repository.setNote(lingerId, "副歌反复出现")
        repository.addTag(lingerId, "  Chorus ")
        repository.addTag(lingerId, "连读")
        repository.setFamiliarity(lingerId, Familiarity.LEARNING)
        repository.setOverride(lingerId, UserOverrideField.MEANING, "（此处）久久不散")
        repository.setHidden(memoryId, true)
        repository.setGrammarPointHidden("track-1", "track-1", "en|line|1", "participle", true)

        val beforeLexemes = lexemeDao.lexemes()
        val beforeOccurrences = lexemeDao.occurrences()
        val beforeLines = trackDao.observeLyricLines(line.trackId).first()

        val json = repository.exportJson(1_700_000_000_000L)
        // The file names lexemes by their stable identity, not by local row ids.
        assertTrue(json.contains(LINGER_UUID))
        assertTrue(json.contains(MEMORY_UUID))

        userContentDao.clearAllUserContent()
        assertTrue(userContentDao.contents().isEmpty())
        assertTrue(userContentDao.tags().isEmpty())
        assertTrue(userContentDao.overrides().isEmpty())

        val result = repository.restoreJson(json)

        assertEquals(UserContentRestoreResult.Restored(2), result)
        val lingerContent = repository.observeContent(lingerId).first()!!
        assertEquals("副歌反复出现", lingerContent.note)
        assertEquals(Familiarity.LEARNING, lingerContent.familiarity)
        assertEquals(listOf("chorus", "连读"), repository.observeTags(lingerId).first())
        assertEquals(
            "（此处）久久不散",
            repository.observeOverride(lingerId, UserOverrideField.MEANING).first(),
        )
        assertTrue(repository.observeHiddenLexemeIds(line.trackId).first().contains(memoryId))
        assertEquals(
            listOf("en|line|1"),
            repository.hiddenGrammarPoints().map { it.lineKey },
        )

        // The round trip did not touch anything the learner does not own.
        assertEquals(beforeLexemes, lexemeDao.lexemes())
        assertEquals(beforeOccurrences, lexemeDao.occurrences())
        assertEquals(beforeLines, trackDao.observeLyricLines(line.trackId).first())
    }

    @Test
    fun entriesForUnknownLexemesAreSkippedAndCounted() = runBlocking {
        val line = seedLine("linger")
        val lingerId = seedLexeme("linger", LINGER_UUID, line)
        val json = encodeUserContent(
            UserContentExportDocument(
                exportedAt = 1_700_000_000_000L,
                lexemes = listOf(
                    ExportedLexemeContent(
                        externalUuid = LINGER_UUID,
                        note = "从文件恢复的笔记",
                    ),
                    ExportedLexemeContent(
                        externalUuid = "99999999-0000-0000-0000-000000000000",
                        note = "本机没有这个词条",
                    ),
                ),
            ),
        )

        val result = repository.restoreJson(json)

        assertEquals(UserContentRestoreResult.PartiallyRestored(1, 1), result)
        assertEquals("从文件恢复的笔记", repository.observeContent(lingerId).first()!!.note)
        // Unknown UUIDs must not create rows of their own.
        assertEquals(1, userContentDao.contents().size)
    }

    @Test
    fun anUnsupportedVersionIsRejectedAndWritesNothing() = runBlocking {
        val line = seedLine("linger")
        val lingerId = seedLexeme("linger", LINGER_UUID, line)
        repository.setNote(lingerId, "保留的笔记")
        val beforeContents = userContentDao.contents()
        val beforeOverrides = userContentDao.overrides()

        val result = repository.restoreJson(
            """{"format":"$USER_CONTENT_EXPORT_FORMAT","version":99,"exportedAt":1,
               "lexemes":[{"externalUuid":"$LINGER_UUID","note":"不应写入"}]}""",
        )

        assertTrue(result is UserContentRestoreResult.Rejected)
        assertTrue((result as UserContentRestoreResult.Rejected).reason.contains("版本"))
        assertEquals(beforeContents, userContentDao.contents())
        assertEquals(beforeOverrides, userContentDao.overrides())
        assertEquals("保留的笔记", repository.observeContent(lingerId).first()!!.note)
    }

    @Test
    fun aCorruptFileIsRejectedAndWritesNothing() = runBlocking {
        val line = seedLine("linger")
        val lingerId = seedLexeme("linger", LINGER_UUID, line)
        repository.setNote(lingerId, "保留的笔记")
        val beforeContents = userContentDao.contents()

        val result = repository.restoreJson("""{"format":"lyricautopsy-user-content","version":1,""")

        assertTrue(result is UserContentRestoreResult.Rejected)
        assertEquals(beforeContents, userContentDao.contents())
    }

    @Test
    fun anEmptyExportRestoresWithoutErrors() = runBlocking {
        val result = repository.restoreJson(repository.exportJson(1L))

        assertEquals(UserContentRestoreResult.Restored(0), result)
        assertTrue(userContentDao.contents().isEmpty())
    }

    /**
     * The reported count is what the file *wrote*, not how many entries it named:
     * an entry for a known lexeme that carries nothing changes nothing.
     */
    @Test
    fun onlyLexemesThatActuallyReceivedSomethingAreCounted() = runBlocking {
        val line = seedLine("linger")
        val lingerId = seedLexeme("linger", LINGER_UUID, line)
        val memoryId = seedLexeme("memory", MEMORY_UUID, line, start = 6)
        val json = encodeUserContent(
            UserContentExportDocument(
                exportedAt = 1_700_000_000_000L,
                lexemes = listOf(
                    ExportedLexemeContent(
                        externalUuid = LINGER_UUID,
                        note = "只恢复这一条",
                    ),
                    // Known lexeme, but every field is the default: nothing to write.
                    ExportedLexemeContent(externalUuid = MEMORY_UUID),
                ),
            ),
        )

        val result = repository.restoreJson(json)

        assertEquals(UserContentRestoreResult.Restored(1), result)
        assertEquals("只恢复这一条", repository.observeContent(lingerId).first()!!.note)
        assertNull(repository.observeContent(memoryId).first())
        // No empty content row was created for the default-only entry.
        assertEquals(1, userContentDao.contents().size)
    }

    @Test
    fun songTransferExportsAndRestoresOnlyPrivateLexemesOfSelectedSong() = runBlocking {
        val selectedLine = seedLine("selected")
        val otherLine = seedLine("other")
        val selectedId = seedLexeme("selected", SELECTED_UUID, selectedLine)
        val sharedId = seedLexeme("shared", SHARED_UUID, selectedLine, start = 0)
        val otherId = seedLexeme("other", OTHER_UUID, otherLine)
        addOccurrence(sharedId, otherLine, "shared")
        repository.setNote(selectedId, "当前歌曲原笔记")
        repository.setFamiliarity(selectedId, Familiarity.KNOWN)
        repository.setHidden(selectedId, true)
        repository.addTag(selectedId, "当前标签")
        repository.setOverride(selectedId, UserOverrideField.MEANING, "当前纠正")
        repository.setNote(sharedId, "共享词条原笔记")
        repository.setNote(otherId, "另一首歌曲原笔记")

        val preview = repository.previewTrackTransfer(selectedLine.trackId)
        assertEquals(1, preview.lexemeCount)
        assertEquals(1, preview.noteCount)
        assertEquals(1, preview.tagCount)
        assertEquals(1, preview.meaningCorrectionCount)
        assertEquals(1, preview.protectedSharedLexemeCount)

        val json = repository.exportTrackJson(selectedLine.trackId, 1_700_000_000_000L)
        assertTrue(json.contains(SELECTED_UUID))
        assertTrue(!json.contains(SHARED_UUID))
        assertTrue(!json.contains(OTHER_UUID))

        val incoming = encodeUserContent(
            UserContentExportDocument(
                exportedAt = 1_700_000_000_001L,
                lexemes = listOf(
                    ExportedLexemeContent(
                        externalUuid = SELECTED_UUID,
                        note = "新笔记",
                        tags = listOf("新标签"),
                        meaningOverride = "新纠正",
                    ),
                    ExportedLexemeContent(externalUuid = SHARED_UUID, note = "不可覆盖共享词条"),
                    ExportedLexemeContent(externalUuid = OTHER_UUID, note = "不可写入另一首"),
                ),
            ),
        )
        val beforeCancelledPreview = userContentDao.contents()
        val beforeCancelledTags = userContentDao.lexemeTags()
        val beforeCancelledOverrides = userContentDao.overrides()
        val importPreview = repository.previewTrackRestore(selectedLine.trackId, incoming)
        assertTrue(importPreview.compatible)
        assertEquals(1, importPreview.lexemeCount)
        assertEquals(2, importPreview.skippedCount)
        // Choosing a file and reviewing its impact is the cancelable phase; it is read-only.
        assertEquals(beforeCancelledPreview, userContentDao.contents())
        assertEquals(beforeCancelledTags, userContentDao.lexemeTags())
        assertEquals(beforeCancelledOverrides, userContentDao.overrides())
        assertEquals(
            UserContentRestoreResult.PartiallyRestored(1, 2),
            repository.restoreTrackJson(selectedLine.trackId, incoming),
        )

        assertEquals("新笔记", repository.observeContent(selectedId).first()!!.note)
        assertEquals(Familiarity.KNOWN, repository.observeContent(selectedId).first()!!.familiarity)
        assertTrue(repository.observeContent(selectedId).first()!!.hidden)
        assertEquals(listOf("当前标签", "新标签"), repository.observeTags(selectedId).first().sorted())
        assertEquals("新纠正", repository.observeOverride(selectedId, UserOverrideField.MEANING).first())
        assertEquals("共享词条原笔记", repository.observeContent(sharedId).first()!!.note)
        assertEquals("另一首歌曲原笔记", repository.observeContent(otherId).first()!!.note)
    }

    @Test
    fun incompatibleSongTransferLeavesSelectedAndOtherSongUntouched() = runBlocking {
        val selectedLine = seedLine("selected")
        val otherLine = seedLine("other")
        val selectedId = seedLexeme("selected", SELECTED_UUID, selectedLine)
        val otherId = seedLexeme("other", OTHER_UUID, otherLine)
        repository.setNote(selectedId, "选中歌曲原笔记")
        repository.setNote(otherId, "另一首原笔记")
        val before = userContentDao.contents()

        val incompatible = """{"format":"$USER_CONTENT_EXPORT_FORMAT","version":99,"exportedAt":1,"lexemes":[]}"""
        assertTrue(!repository.previewTrackRestore(selectedLine.trackId, incompatible).compatible)
        assertTrue(repository.restoreTrackJson(selectedLine.trackId, incompatible) is UserContentRestoreResult.Rejected)
        assertEquals(before, userContentDao.contents())
        assertEquals("选中歌曲原笔记", repository.observeContent(selectedId).first()!!.note)
        assertEquals("另一首原笔记", repository.observeContent(otherId).first()!!.note)
    }

    // --- fixtures -----------------------------------------------------------

    private suspend fun seedLine(text: String): LyricLineEntity {
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "track-uuid-${System.nanoTime()}",
                title = "Midnight Static",
                artist = null,
                durationMs = null,
                primaryLanguage = "en",
                sourceFingerprint = "fingerprint-${System.nanoTime()}",
                createdAt = 1_700_000_000_000L,
            ),
        )
        trackDao.insertLyricLines(
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = text,
                    startTimeMs = 1_000L,
                    endTimeMs = 3_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = text,
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                ),
            ),
        )
        return trackDao.observeLyricLines(trackId).first().single()
    }

    private suspend fun seedLexeme(
        form: String,
        uuid: String,
        line: LyricLineEntity,
        start: Int = 0,
    ): Long {
        lexemeDao.upsertLexemesForVersion(
            line.trackId,
            line.versionUuid,
            listOf(
                LexemeWrite(
                    lexeme = LexemeEntity(
                        externalUuid = uuid,
                        language = "en",
                        normalizedForm = form,
                        displayForm = form,
                        partOfSpeech = "verb",
                        ipa = "/ˈlɪŋɡər/",
                        baseMeaning = "逗留；萦绕不去",
                        meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                        createdAt = 1_700_000_000_000L,
                    ),
                    occurrences = listOf(
                        OccurrenceEntity(
                            lexemeId = 0L,
                            lyricLineId = line.lyricLineId,
                            language = "en",
                            surface = form,
                            utf16Start = start,
                            utf16End = start + form.length,
                            contextualMeaning = null,
                            provenance = null,
                            createdAt = 1_700_000_000_000L,
                        ),
                    ),
                ),
            ),
        )
        return lexemeDao.findByExternalUuid(uuid)!!.lexemeId
    }

    private suspend fun addOccurrence(lexemeId: Long, line: LyricLineEntity, form: String) {
        lexemeDao.insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = lexemeId,
                    lyricLineId = line.lyricLineId,
                    language = "en",
                    surface = form,
                    utf16Start = 0,
                    utf16End = form.length,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = 1_700_000_000_000L,
                ),
            ),
        )
    }

    private companion object {
        const val LINGER_UUID = "77777777-1111-2222-3333-444444444444"
        const val MEMORY_UUID = "88888888-1111-2222-3333-444444444444"
        const val SELECTED_UUID = "11111111-1111-2222-3333-444444444444"
        const val SHARED_UUID = "22222222-1111-2222-3333-444444444444"
        const val OTHER_UUID = "33333333-1111-2222-3333-444444444444"
    }
}
