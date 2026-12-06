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
        repository.setGrammarPointHidden("track-1", "en|line|1", "participle", true)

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
        lexemeDao.upsertLexemesForTrack(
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

    private companion object {
        const val LINGER_UUID = "77777777-1111-2222-3333-444444444444"
        const val MEMORY_UUID = "88888888-1111-2222-3333-444444444444"
    }
}
