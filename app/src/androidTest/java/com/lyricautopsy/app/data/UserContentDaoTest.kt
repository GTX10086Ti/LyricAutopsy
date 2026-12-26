package com.lyricautopsy.app.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.usercontent.LexemeUserContent
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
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
 * AC1/AC2 at the persistence seam: user content, tags, overrides and hidden
 * grammar points live in their own tables, and every write leaves lexemes,
 * occurrences, lyric lines and language packs byte-for-byte unchanged.
 */
@RunWith(AndroidJUnit4::class)
class UserContentDaoTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var repository: UserContentRepository
    private lateinit var userContentDao: UserContentDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var trackDao: TrackDao
    private lateinit var languagePackDao: LanguagePackDao

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        userContentDao = database.userContentDao()
        lexemeDao = database.lexemeDao()
        trackDao = database.trackDao()
        languagePackDao = database.languagePackDao()
        repository = UserContentRepositoryImpl(userContentDao, lexemeDao)
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun writesToUserContentNeverChangeSourceOrGeneratedRows() = runBlocking {
        val line = seedTrackAndLine("Every memory seems to linger in the dark.")
        val lexemeId = seedLexeme(line)
        val beforeLexemes = lexemeDao.lexemes()
        val beforeOccurrences = lexemeDao.occurrences()
        val beforeLines = trackDao.observeLyricLines(line.trackId).first()
        val beforePacks = languagePackDao.packs()

        repository.setNote(lexemeId, "副歌里出现")
        repository.setFamiliarity(lexemeId, Familiarity.KNOWN)
        repository.setHidden(lexemeId, true)
        repository.addTag(lexemeId, "  副歌  Chorus ")
        repository.setOverride(lexemeId, UserOverrideField.MEANING, "（此处）久久不散")
        repository.setGrammarPointHidden("track-uuid", "track-uuid", "en|line|1", "participle", true)

        // Source/generated layers are untouched, field for field.
        assertEquals(beforeLexemes, lexemeDao.lexemes())
        assertEquals(beforeOccurrences, lexemeDao.occurrences())
        assertEquals(beforeLines, trackDao.observeLyricLines(line.trackId).first())
        assertEquals(beforePacks, languagePackDao.packs())
        assertEquals("逗留；萦绕不去", lexemeDao.findByExternalUuid(LEXEME_UUID)!!.baseMeaning)
        assertEquals(
            LexemeProvenance.DICTIONARY.storageKey,
            lexemeDao.findByExternalUuid(LEXEME_UUID)!!.meaningSource,
        )

        // And the user layer really holds the values.
        val content = repository.observeContent(lexemeId).first()!!
        assertEquals("副歌里出现", content.note)
        assertEquals(Familiarity.KNOWN, content.familiarity)
        assertTrue(content.hidden)
        assertEquals(listOf("副歌 chorus"), repository.observeTags(lexemeId).first())
        assertEquals(
            "（此处）久久不散",
            repository.observeOverride(lexemeId, UserOverrideField.MEANING).first(),
        )
        assertEquals(
            listOf(ExportedHiddenPoint("track-uuid", "en|line|1", "participle")),
            repository.hiddenGrammarPoints().map {
                ExportedHiddenPoint(it.trackExternalUuid, it.lineKey, it.pointKey)
            },
        )
    }

    @Test
    fun tagsAreTrimmedLowercasedAndDeduplicated() = runBlocking {
        val line = seedTrackAndLine("linger")
        val lexemeId = seedLexeme(line)

        repository.addTag(lexemeId, "  Chorus ")
        repository.addTag(lexemeId, "chorus")
        repository.addTag(lexemeId, "CHORUS")
        repository.addTag(lexemeId, "   ")

        assertEquals(listOf("chorus"), repository.observeTags(lexemeId).first())
        // One shared tag row, one link: case/space variants are one tag.
        assertEquals(1, userContentDao.tags().size)
        assertEquals(1, userContentDao.lexemeTags().size)

        repository.removeTag(lexemeId, "CHORUS")
        assertTrue(repository.observeTags(lexemeId).first().isEmpty())
        // Detaching never deletes the shared tag itself.
        assertEquals(1, userContentDao.tags().size)
    }

    @Test
    fun hiddenLexemeIdsAreDistinctAcrossTheTracksOccurrences() = runBlocking {
        val trackId = insertTrack()
        val lines = insertLines(trackId, listOf("linger here", "linger again"))
        val lexemeId = seedLexeme(
            write(
                normalizedForm = "linger",
                lineIds = lines.map { it.lyricLineId },
            ),
        )

        repository.setHidden(lexemeId, true)

        // The word occurs on two lines but is one hidden learning unit.
        assertEquals(setOf(lexemeId), repository.observeHiddenLexemeIds(trackId).first())
        val otherTrack = insertTrack()
        assertEquals(emptySet<Long>(), repository.observeHiddenLexemeIds(otherTrack).first())
    }

    @Test
    fun aMeaningOverrideKeepsOneRowPerFieldAndCanBeCleared() = runBlocking {
        val line = seedTrackAndLine("linger")
        val lexemeId = seedLexeme(line)

        repository.setOverride(lexemeId, UserOverrideField.MEANING, "第一次")
        repository.setOverride(lexemeId, UserOverrideField.MEANING, "第二次")

        assertEquals(1, userContentDao.overrides().size)
        assertEquals("第二次", userContentDao.overrides().single().value)

        repository.clearOverride(lexemeId, UserOverrideField.MEANING)
        assertTrue(userContentDao.overrides().isEmpty())
        // The source meaning was never involved.
        assertEquals("逗留；萦绕不去", lexemeDao.findByExternalUuid(LEXEME_UUID)!!.baseMeaning)
    }

    @Test
    fun aBlankOverrideClearsInsteadOfStoringEmptyText() = runBlocking {
        val line = seedTrackAndLine("linger")
        val lexemeId = seedLexeme(line)

        repository.setOverride(lexemeId, UserOverrideField.MEANING, "纠正")
        repository.setOverride(lexemeId, UserOverrideField.MEANING, "   ")

        assertTrue(userContentDao.overrides().isEmpty())
    }

    @Test
    fun trackProjectionCarriesNoteTagsHiddenAndOverrideForEveryLexeme() = runBlocking {
        val trackId = insertTrack()
        val lines = insertLines(trackId, listOf("Every memory seems to linger", "linger"))
        val lingerId = seedLexeme(write("linger", lines.map { it.lyricLineId }))
        val memoryId = seedLexeme(
            write(
                "memory",
                listOf(lines.first().lyricLineId),
                start = 6,
                uuid = "88888888-aaaa-bbbb-cccc-444444444444",
            ),
        )

        repository.setNote(lingerId, "反复出现")
        repository.addTag(lingerId, "Chorus")
        repository.setOverride(lingerId, UserOverrideField.MEANING, "久久不散")
        repository.setHidden(memoryId, true)

        val projection = repository.observeTrackUserContent(trackId).first()

        // Every lexeme of the track appears, even untouched ones, so the UI never
        // has to distinguish "absent" from "empty".
        assertEquals(setOf(lingerId, memoryId), projection.keys)
        assertEquals("反复出现", projection.getValue(lingerId).note)
        assertEquals(listOf("chorus"), projection.getValue(lingerId).tags)
        assertEquals("久久不散", projection.getValue(lingerId).meaningOverride)
        assertFalse(projection.getValue(lingerId).hidden)
        assertTrue(projection.getValue(memoryId).hidden)
        assertEquals(Familiarity.UNKNOWN, projection.getValue(memoryId).familiarity)
    }

    /**
     * The correction field is a query parameter, not a literal: the same read can
     * project any override field, and a value stored under another field is never
     * mistaken for the meaning.
     */
    @Test
    fun theTrackProjectionTakesTheOverrideFieldAsAParameter() = runBlocking {
        val trackId = insertTrack()
        val lines = insertLines(trackId, listOf("linger here"))
        val lexemeId = seedLexeme(write("linger", lines.map { it.lyricLineId }))
        userContentDao.upsertOverride(
            UserOverrideEntity(
                lexemeId = lexemeId,
                field = UserOverrideField.IPA.storageKey,
                value = "ˈlɪŋɡə",
                updatedAt = 1_700_000_000_000L,
            ),
        )

        assertNull(
            userContentDao.observeTrackContentRows(trackId, UserOverrideField.MEANING.storageKey)
                .first()
                .single()
                .meaningOverride,
        )
        assertEquals(
            "ˈlɪŋɡə",
            userContentDao.observeTrackContentRows(trackId, UserOverrideField.IPA.storageKey)
                .first()
                .single()
                .meaningOverride,
        )
    }

    @Test
    fun hiddenGrammarPointsAreOneMarkerPerStableKey() = runBlocking {
        repository.setGrammarPointHidden("track-uuid", "track-uuid", "ja|昨日|1", "te-form", true)
        repository.setGrammarPointHidden("track-uuid", "track-uuid", "ja|昨日|1", "te-form", true)

        assertEquals(1, userContentDao.hiddenGrammarPoints().size)

        repository.setGrammarPointHidden("track-uuid", "track-uuid", "ja|昨日|1", "te-form", false)
        assertTrue(userContentDao.hiddenGrammarPoints().isEmpty())
    }

    @Test
    fun clearingTheUserLayerLeavesLexemesAndOccurrencesIntact() = runBlocking {
        val line = seedTrackAndLine("linger")
        val lexemeId = seedLexeme(line)
        repository.setNote(lexemeId, "笔记")
        repository.addTag(lexemeId, "chorus")
        val beforeLexemes = lexemeDao.lexemes()
        val beforeOccurrences = lexemeDao.occurrences()

        userContentDao.clearAllUserContent()

        assertTrue(repository.observeTrackUserContent(line.trackId).first().values.none {
            it.hasAnyContent
        })
        assertEquals(beforeLexemes, lexemeDao.lexemes())
        assertEquals(beforeOccurrences, lexemeDao.occurrences())
    }

    @Test
    fun observeContentOfAnUntouchedLexemeIsNull() = runBlocking {
        val line = seedTrackAndLine("linger")
        val lexemeId = seedLexeme(line)

        assertNull(repository.observeContent(lexemeId).first())
        assertEquals(emptyList<String>(), repository.observeTags(lexemeId).first())
        assertNull(repository.observeOverride(lexemeId, UserOverrideField.MEANING).first())
        assertEquals(
            LexemeUserContent(lexemeId = lexemeId, hidden = false),
            repository.observeTrackUserContent(line.trackId).first().getValue(lexemeId),
        )
    }

    // --- fixtures -----------------------------------------------------------

    private data class ExportedHiddenPoint(
        val trackExternalUuid: String,
        val lineKey: String,
        val pointKey: String,
    )

    private fun write(
        normalizedForm: String,
        lineIds: List<Long>,
        start: Int = 0,
        uuid: String = LEXEME_UUID,
    ): LexemeWrite = LexemeWrite(
        lexeme = LexemeEntity(
            externalUuid = uuid,
            language = "en",
            normalizedForm = normalizedForm,
            displayForm = normalizedForm,
            partOfSpeech = "verb",
            ipa = "/ˈlɪŋɡər/",
            baseMeaning = "逗留；萦绕不去",
            meaningSource = LexemeProvenance.DICTIONARY.storageKey,
            createdAt = 1_700_000_000_000L,
        ),
        occurrences = lineIds.map { lineId ->
            OccurrenceEntity(
                lexemeId = 0L,
                lyricLineId = lineId,
                language = "en",
                surface = normalizedForm,
                utf16Start = start,
                utf16End = start + normalizedForm.length,
                contextualMeaning = null,
                provenance = null,
                createdAt = 1_700_000_000_000L,
            )
        },
    )

    private suspend fun seedTrackAndLine(text: String): LyricLineEntity {
        val trackId = insertTrack()
        return insertLines(trackId, listOf(text)).first()
    }

    private suspend fun seedLexeme(line: LyricLineEntity): Long {
        lexemeDao.upsertLexemesForVersion(
            line.trackId,
            line.versionUuid,
            listOf(write("linger", listOf(line.lyricLineId))),
        )
        return lexemeDao.findByExternalUuid(LEXEME_UUID)!!.lexemeId
    }

    private suspend fun seedLexeme(write: LexemeWrite): Long {
        val lineId = write.occurrences.first().lyricLineId
        var trackId = 0L
        var versionUuid = ""
        database.openHelper.readableDatabase.query(
            "SELECT trackId, versionUuid FROM lyric_lines WHERE id = ?",
            arrayOf(lineId),
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                trackId = cursor.getLong(0)
                versionUuid = cursor.getString(1)
            }
        }
        lexemeDao.upsertLexemesForVersion(
            trackId,
            versionUuid,
            listOf(write),
        )
        return lexemeDao.findByExternalUuid(write.lexeme.externalUuid)!!.lexemeId
    }

    private suspend fun insertTrack(): Long = trackDao.insertTrack(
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

    private suspend fun insertLines(trackId: Long, texts: List<String>): List<LyricLineEntity> {
        trackDao.insertLyricLines(
            texts.mapIndexed { index, text ->
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = index + 1,
                    rawStartTimeMs = 1_000L * (index + 1),
                    rawEndTimeMs = null,
                    rawLineNumber = index + 1,
                    rawText = text,
                    startTimeMs = 1_000L * (index + 1),
                    endTimeMs = 1_000L * (index + 2),
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = text,
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                )
            },
        )
        return trackDao.observeLyricLines(trackId).first()
    }

    private companion object {
        const val LEXEME_UUID = "77777777-aaaa-bbbb-cccc-444444444444"
    }
}
