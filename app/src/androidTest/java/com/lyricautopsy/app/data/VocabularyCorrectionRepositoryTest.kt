package com.lyricautopsy.app.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.migration.MigrationUserContentExport
import com.lyricautopsy.app.migration.RoomMigrationUserContentExportSource
import com.lyricautopsy.app.usercontent.ExportedLexemeContent
import com.lyricautopsy.app.usercontent.FieldOrigin
import com.lyricautopsy.app.usercontent.LexemeUserContent
import com.lyricautopsy.app.usercontent.UserContentExportDocument
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import com.lyricautopsy.app.usercontent.UserContentRestoreResult
import com.lyricautopsy.app.usercontent.encodeUserContent
import com.lyricautopsy.app.usercontent.resolveLexemeFields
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
 * Ticket 10 at the real Room seam: independent meaning/IPA/kana corrections,
 * language compatibility refusal, reset fallback behavior and meaning-only
 * legacy transfers that never confuse pronunciation with meaning.
 */
@RunWith(AndroidJUnit4::class)
class VocabularyCorrectionRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseName = "ticket10-correction-test.db"
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var userContentDao: UserContentDao
    private lateinit var reviewStateDao: ReviewStateDao
    private lateinit var repository: UserContentRepository

    @Before
    fun openDatabase() {
        context.deleteDatabase(databaseName)
        database = open()
    }

    @After
    fun cleanUp() {
        if (::database.isInitialized) runCatching { database.close() }
        context.deleteDatabase(databaseName)
    }

    private fun open(): LyricAutopsyDatabase =
        Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, databaseName)
            .allowMainThreadQueries()
            .build()
            .also { db ->
                trackDao = db.trackDao()
                lexemeDao = db.lexemeDao()
                userContentDao = db.userContentDao()
                reviewStateDao = db.reviewStateDao()
                repository = UserContentRepositoryImpl(userContentDao, lexemeDao)
            }

    private fun reopen() {
        database.close()
        database = open()
    }

    @Test
    fun savedMeaningAndPronunciationSurviveReopenAndResolvePerField() = runBlocking {
        val line = seedTrackAndLine("Every memory seems to linger in the dark.")
        val lexemeId = seedLexeme(line, "linger", "en")

        repository.setOverride(lexemeId, UserOverrideField.MEANING, "久久不散")
        repository.setOverride(lexemeId, UserOverrideField.IPA, "/ˈlɪŋɡə/")
        val noteBefore = "副歌出现"
        repository.setNote(lexemeId, noteBefore)
        repository.addTag(lexemeId, "chorus")
        repository.setFamiliarity(lexemeId, Familiarity.LEARNING)
        repository.setHidden(lexemeId, true)
        val dueAt = 1_800_000_000_000L
        reviewStateDao.upsertState(
            ReviewStateEntity(
                lexemeId = lexemeId,
                lastRating = "FUZZY",
                lastReviewedAt = 1_700_000_000_000L,
                dueAt = dueAt,
                reviewCount = 4,
                updatedAt = 1_700_000_000_000L,
            ),
        )

        reopen()

        assertEquals("久久不散", repository.observeOverride(lexemeId, UserOverrideField.MEANING).first())
        assertEquals("/ˈlɪŋɡə/", repository.observeOverride(lexemeId, UserOverrideField.IPA).first())
        assertNull(repository.observeOverride(lexemeId, UserOverrideField.READING).first())

        val word = lexemeDao.findByExternalUuid(LEXEME_UUID)!!
        val content = repository.observeContent(lexemeId).first()!!
        val resolved = resolveLexemeFields(
            language = "en",
            builtInMeaning = word.baseMeaning,
            builtInIpa = word.ipa,
            builtInReading = word.reading,
            builtInPartOfSpeech = word.partOfSpeech,
            meaningOverride = repository.observeOverride(lexemeId, UserOverrideField.MEANING).first(),
            ipaOverride = repository.observeOverride(lexemeId, UserOverrideField.IPA).first(),
            readingOverride = repository.observeOverride(lexemeId, UserOverrideField.READING).first(),
        )
        assertEquals("久久不散", resolved.meaning.value)
        assertEquals(FieldOrigin.USER_CORRECTION, resolved.meaning.origin)
        assertEquals("/ˈlɪŋɡə/", resolved.pronunciation.value)
        assertEquals(FieldOrigin.USER_CORRECTION, resolved.pronunciation.origin)
        assertEquals("verb", resolved.partOfSpeech.value)
        assertEquals(FieldOrigin.BUILT_IN, resolved.partOfSpeech.origin)

        // Built-in source columns are never mutated by a correction.
        assertEquals("逗留；萦绕不去", word.baseMeaning)
        assertEquals("/ˈlɪŋɡər/", word.ipa)
        // And unrelated learner data survives the reopen and the correction writes.
        assertEquals(noteBefore, content.note)
        assertEquals(listOf("chorus"), repository.observeTags(lexemeId).first())
        assertEquals(Familiarity.LEARNING, content.familiarity)
        assertTrue(content.hidden)
        val state = reviewStateDao.stateFor(lexemeId)!!
        assertEquals(dueAt, state.dueAt)
        assertEquals(4, state.reviewCount)
        assertEquals("FUZZY", state.lastRating)
    }

    @Test
    fun resettingOneFieldRevealsChangedFallbackAndPreservesEverythingElse() = runBlocking {
        val line = seedTrackAndLine("Every memory seems to linger in the dark.")
        val lexemeId = seedLexeme(line, "linger", "en")
        repository.setNote(lexemeId, "保留笔记")
        repository.addTag(lexemeId, "重点")
        repository.setFamiliarity(lexemeId, Familiarity.KNOWN)
        repository.setHidden(lexemeId, true)
        repository.setOverride(lexemeId, UserOverrideField.MEANING, "久久不散")
        repository.setOverride(lexemeId, UserOverrideField.IPA, "/ˈlɪŋɡə/")
        reviewStateDao.upsertState(
            ReviewStateEntity(
                lexemeId = lexemeId,
                lastRating = "KNOW",
                lastReviewedAt = 1_700_000_000_000L,
                dueAt = 1_800_000_000_000L,
                reviewCount = 2,
                updatedAt = 1_700_000_000_000L,
            ),
        )

        // A dictionary refresh changes the built-in pronunciation and meaning.
        lexemeDao.refreshLexemeDictionaryFields(
            lexemeId = lexemeId,
            displayForm = "linger",
            partOfSpeech = "verb",
            ipa = "/ˈlɪŋɡə(r)/",
            reading = null,
            baseMeaning = "新内置释义",
            meaningSource = LexemeProvenance.DICTIONARY.storageKey,
        )

        repository.clearOverride(lexemeId, UserOverrideField.IPA)

        assertNull(repository.observeOverride(lexemeId, UserOverrideField.IPA).first())
        assertEquals("久久不散", repository.observeOverride(lexemeId, UserOverrideField.MEANING).first())
        val afterPronReset = lexemeDao.findByExternalUuid(LEXEME_UUID)!!
        assertEquals("/ˈlɪŋɡə(r)/", afterPronReset.ipa)
        assertEquals("新内置释义", afterPronReset.baseMeaning)
        val contentAfterPronReset = repository.observeContent(lexemeId).first()!!
        assertEquals("保留笔记", contentAfterPronReset.note)
        assertEquals(listOf("重点"), repository.observeTags(lexemeId).first())
        assertEquals(Familiarity.KNOWN, contentAfterPronReset.familiarity)
        assertTrue(contentAfterPronReset.hidden)
        assertEquals(1_800_000_000_000L, reviewStateDao.stateFor(lexemeId)!!.dueAt)
        assertEquals(2, reviewStateDao.stateFor(lexemeId)!!.reviewCount)

        repository.clearOverride(lexemeId, UserOverrideField.MEANING)

        assertNull(repository.observeOverride(lexemeId, UserOverrideField.MEANING).first())
        val afterBothResets = repository.observeContent(lexemeId).first()!!
        val resolved = resolveLexemeFields(
            language = "en",
            builtInMeaning = afterPronReset.baseMeaning,
            builtInIpa = afterPronReset.ipa,
            builtInReading = afterPronReset.reading,
            builtInPartOfSpeech = afterPronReset.partOfSpeech,
            meaningOverride = afterBothResets.meaningOverride,
            ipaOverride = afterBothResets.ipaOverride,
            readingOverride = afterBothResets.readingOverride,
        )
        assertEquals("新内置释义", resolved.meaning.value)
        assertEquals(FieldOrigin.BUILT_IN, resolved.meaning.origin)
        assertEquals("/ˈlɪŋɡə(r)/", resolved.pronunciation.value)
        assertEquals(FieldOrigin.BUILT_IN, resolved.pronunciation.origin)
    }

    @Test
    fun resettingWithNoFallbackShowsMissingWithoutTouchingTheOtherFields() = runBlocking {
        val line = seedTrackAndLine("Every memory seems to linger in the dark.")
        val lexemeId = seedLexeme(line, "linger", "en")
        lexemeDao.refreshLexemeDictionaryFields(
            lexemeId = lexemeId,
            displayForm = "linger",
            partOfSpeech = null,
            ipa = null,
            reading = null,
            baseMeaning = null,
            meaningSource = null,
        )
        repository.setOverride(lexemeId, UserOverrideField.MEANING, "我的释义")
        repository.setOverride(lexemeId, UserOverrideField.IPA, "/x/")
        repository.setNote(lexemeId, "笔记")

        repository.clearOverride(lexemeId, UserOverrideField.IPA)

        assertNull(repository.observeOverride(lexemeId, UserOverrideField.IPA).first())
        assertEquals("我的释义", repository.observeOverride(lexemeId, UserOverrideField.MEANING).first())
        val word = lexemeDao.findByExternalUuid(LEXEME_UUID)!!
        assertNull(word.ipa)
        assertNull(word.baseMeaning)
        assertEquals("笔记", repository.observeContent(lexemeId).first()!!.note)
    }

    @Test
    fun incompatibleFieldWritesAreRefusedAndLeaveStoredRowsUntouched() = runBlocking {
        val enLine = seedTrackAndLine("Happy rain", language = "en", trackUuid = "track-en")
        val enId = seedLexeme(enLine, "linger", "en", uuid = "uuid-en")
        val jaLine = seedTrackAndLine("声だけが残っている。", language = "ja", trackUuid = "track-ja")
        val jaId = seedLexeme(jaLine, "残る", "ja", uuid = "uuid-ja", baseMeaning = "残留", reading = "のこる")

        repository.setOverride(enId, UserOverrideField.IPA, "/ˈlɪŋɡə/")
        repository.setOverride(jaId, UserOverrideField.READING, "のこる")
        repository.setOverride(jaId, UserOverrideField.MEANING, "留下")
        val before = userContentDao.overrides()

        val enReading = runCatching {
            repository.setOverride(enId, UserOverrideField.READING, "よみ")
        }
        val jaIpa = runCatching {
            repository.setOverride(jaId, UserOverrideField.IPA, "/nokoɾɯ/")
        }
        val blankField = userContentDao.upsertOverride(
            UserOverrideEntity(
                lexemeId = enId,
                field = " ",
                value = "x",
                updatedAt = NOW,
            ),
        )
        val unknownField = userContentDao.upsertOverride(
            UserOverrideEntity(
                lexemeId = enId,
                field = "PART_OF_SPEECH",
                value = "名词",
                updatedAt = NOW,
            ),
        )

        assertTrue(enReading.exceptionOrNull() is IllegalArgumentException)
        assertTrue(jaIpa.exceptionOrNull() is IllegalArgumentException)
        assertEquals(-1L, blankField)
        assertEquals(-1L, unknownField)
        assertEquals(before, userContentDao.overrides())
        assertEquals("/ˈlɪŋɡə/", repository.observeOverride(enId, UserOverrideField.IPA).first())
        assertNull(repository.observeOverride(enId, UserOverrideField.READING).first())
        assertNull(repository.observeOverride(jaId, UserOverrideField.IPA).first())
        assertEquals("のこる", repository.observeOverride(jaId, UserOverrideField.READING).first())
        assertEquals("留下", repository.observeOverride(jaId, UserOverrideField.MEANING).first())

        // Clearing with an incompatible field is refused too.
        val badClear = runCatching { repository.clearOverride(enId, UserOverrideField.READING) }
        assertTrue(badClear.exceptionOrNull() is IllegalArgumentException)
        assertEquals(before, userContentDao.overrides())
    }

    @Test
    fun dictionaryRefreshWithNullsDoesNotClobberStoredFieldsOrCorrections() = runBlocking {
        val line = seedTrackAndLine("Every memory seems to linger in the dark.")
        val lexemeId = seedLexeme(line, "linger", "en")
        repository.setOverride(lexemeId, UserOverrideField.MEANING, "久久不散")
        repository.setOverride(lexemeId, UserOverrideField.IPA, "/ˈlɪŋɡə/")

        val before = lexemeDao.findByExternalUuid(LEXEME_UUID)!!
        lexemeDao.upsertLexemesForVersion(
            line.trackId,
            line.versionUuid,
            listOf(
                LexemeWrite(
                    lexeme = LexemeEntity(
                        externalUuid = LEXEME_UUID,
                        language = "en",
                        normalizedForm = "linger",
                        displayForm = "linger",
                        partOfSpeech = null,
                        ipa = null,
                        reading = null,
                        baseMeaning = null,
                        meaningSource = null,
                        createdAt = NOW,
                    ),
                    occurrences = emptyList(),
                ),
            ),
        )

        val after = lexemeDao.findByExternalUuid(LEXEME_UUID)!!
        assertEquals(before.ipa, after.ipa)
        assertEquals(before.baseMeaning, after.baseMeaning)
        assertEquals(before.partOfSpeech, after.partOfSpeech)
        assertEquals("久久不散", repository.observeOverride(lexemeId, UserOverrideField.MEANING).first())
        assertEquals("/ˈlɪŋɡə/", repository.observeOverride(lexemeId, UserOverrideField.IPA).first())
    }

    @Test
    fun standaloneMeaningOnlyTransferNeverMistakesPronunciationForMeaningOrClearsIt() = runBlocking {
        val line = seedTrackAndLine("Every memory seems to linger in the dark.")
        val lexemeId = seedLexeme(line, "linger", "en")
        repository.setOverride(lexemeId, UserOverrideField.IPA, "/ˈlɪŋɡə/")

        // A pronunciation-only edit produces no meaning-only export entry.
        val pronunciationOnlyJson = repository.exportJson(NOW)
        assertFalse(pronunciationOnlyJson.contains("/ˈlɪŋɡə/"))
        assertFalse(pronunciationOnlyJson.contains("\"meaningOverride\":\"/ˈlɪŋɡə/\""))

        repository.setOverride(lexemeId, UserOverrideField.MEANING, "久久不散")
        val exported = repository.exportJson(NOW)
        assertTrue(exported.contains("久久不散"))
        assertFalse(exported.contains("/ˈlɪŋɡə/"))

        // Replace the meaning but keep the pronunciation override stored.
        repository.setOverride(lexemeId, UserOverrideField.MEANING, "临时释义")
        repository.setOverride(lexemeId, UserOverrideField.IPA, "/ˈlɪŋɡə/")
        val restore = encodeUserContent(
            UserContentExportDocument(
                exportedAt = NOW + 1,
                lexemes = listOf(
                    ExportedLexemeContent(
                        externalUuid = LEXEME_UUID,
                        meaningOverride = "从文件恢复的释义",
                    ),
                ),
            ),
        )
        assertEquals(UserContentRestoreResult.Restored(1), repository.restoreJson(restore))

        assertEquals("从文件恢复的释义", repository.observeOverride(lexemeId, UserOverrideField.MEANING).first())
        assertEquals("/ˈlɪŋɡə/", repository.observeOverride(lexemeId, UserOverrideField.IPA).first())
        // One override per field, and pronunciation was never mislabeled as meaning.
        assertEquals(2, userContentDao.overrides().size)
        assertEquals(
            setOf(UserOverrideField.MEANING.storageKey, UserOverrideField.IPA.storageKey),
            userContentDao.overrides().map { it.field }.toSet(),
        )
    }

    @Test
    fun perSongMeaningOnlyTransferIgnoresPronunciationOnlyEditAndPreservesIt() = runBlocking {
        val line = seedTrackAndLine("Every memory seems to linger in the dark.")
        val lexemeId = seedLexeme(line, "linger", "en")
        repository.setOverride(lexemeId, UserOverrideField.IPA, "/ˈlɪŋɡə/")

        val pronunciationOnlyPreview = repository.previewTrackTransfer(line.trackId)
        assertEquals(0, pronunciationOnlyPreview.meaningCorrectionCount)
        assertEquals(0, pronunciationOnlyPreview.lexemeCount)

        val exportedPronunciationOnly = repository.exportTrackJson(line.trackId, NOW)
        assertFalse(exportedPronunciationOnly.contains("/ˈlɪŋɡə/"))

        val incoming = encodeUserContent(
            UserContentExportDocument(
                exportedAt = NOW + 1,
                lexemes = listOf(
                    ExportedLexemeContent(
                        externalUuid = LEXEME_UUID,
                        note = "新笔记",
                        meaningOverride = "新释义",
                    ),
                ),
            ),
        )
        assertEquals(UserContentRestoreResult.Restored(1), repository.restoreTrackJson(line.trackId, incoming))

        assertEquals("新笔记", repository.observeContent(lexemeId).first()!!.note)
        assertEquals("新释义", repository.observeOverride(lexemeId, UserOverrideField.MEANING).first())
        assertEquals("/ˈlɪŋɡə/", repository.observeOverride(lexemeId, UserOverrideField.IPA).first())
    }

    @Test
    fun fullPackageUserContentSectionCarriesIpaAndReadingOverrides() = runBlocking {
        val enLine = seedTrackAndLine("Happy rain", trackUuid = "track-en")
        val enId = seedLexeme(enLine, "linger", "en", uuid = "uuid-en")
        val jaLine = seedTrackAndLine("声だけが残っている。", language = "ja", trackUuid = "track-ja")
        val jaId = seedLexeme(
            jaLine,
            "残る",
            "ja",
            uuid = "uuid-ja",
            baseMeaning = "残留",
            reading = "のこる",
        )
        repository.setOverride(enId, UserOverrideField.MEANING, "久久不散")
        repository.setOverride(enId, UserOverrideField.IPA, "/ˈlɪŋɡə/")
        repository.setOverride(jaId, UserOverrideField.READING, "のこり")

        val snapshot = RoomMigrationUserContentExportSource(
            database.migrationUserContentExportDao(),
        ).snapshot()
        val english = snapshot.entries.single { it.externalUuid == "uuid-en" }
        val japanese = snapshot.entries.single { it.externalUuid == "uuid-ja" }
        assertEquals(
            mapOf(
                UserOverrideField.MEANING.storageKey to "久久不散",
                UserOverrideField.IPA.storageKey to "/ˈlɪŋɡə/",
            ),
            english.overrides.associate { it.field to it.value },
        )
        assertEquals(
            mapOf(UserOverrideField.READING.storageKey to "のこり"),
            japanese.overrides.associate { it.field to it.value },
        )

        val decoded = MigrationUserContentExport.decodeSnapshot(
            MigrationUserContentExport.sectionsOf(snapshot),
        )
        assertEquals(snapshot, decoded)
    }

    @Test
    fun sameLexemeFromAnotherSongReadsTheSameCorrections() = runBlocking {
        val lineA = seedTrackAndLine("Every memory seems to linger here.", trackUuid = "track-a")
        val lexemeId = seedLexeme(lineA, "linger", "en")
        val lineB = seedTrackAndLine("Linger in the dark.", trackUuid = "track-b")
        val sameId = seedOccurrenceFor(lineB, "linger", "en", LEXEME_UUID)
        assertEquals(lexemeId, sameId)

        repository.setOverride(lexemeId, UserOverrideField.MEANING, "久久不散")
        repository.setOverride(lexemeId, UserOverrideField.IPA, "/ˈlɪŋɡə/")

        val contexts = lexemeDao.observeLexemeContexts(lexemeId, "en").first()
        assertEquals(2, contexts.map { it.trackId }.distinct().size)
        assertTrue(contexts.all { it.lexemeId == lexemeId })
        val content = repository.observeTrackUserContent(lineB.trackId).first().getValue(lexemeId)
        assertEquals("久久不散", content.meaningOverride)
        assertEquals("/ˈlɪŋɡə/", content.ipaOverride)
    }

    // --- fixtures -----------------------------------------------------------

    private suspend fun seedTrackAndLine(
        text: String,
        language: String = "en",
        trackUuid: String = "track-uuid",
    ): LyricLineEntity {
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "$trackUuid-${System.nanoTime()}",
                title = "Song $trackUuid",
                artist = null,
                durationMs = null,
                primaryLanguage = language,
                sourceFingerprint = "$trackUuid-fingerprint-${System.nanoTime()}",
                createdAt = NOW,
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
                    language = language,
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                ),
            ),
        )
        return trackDao.observeLyricLines(trackId).first().single()
    }

    private suspend fun seedLexeme(
        line: LyricLineEntity,
        form: String,
        language: String,
        uuid: String = LEXEME_UUID,
        baseMeaning: String? = "逗留；萦绕不去",
        reading: String? = null,
    ): Long {
        val write = LexemeWrite(
            lexeme = LexemeEntity(
                externalUuid = uuid,
                language = language,
                normalizedForm = form,
                displayForm = form,
                partOfSpeech = "verb",
                ipa = if (language == "en") "/ˈlɪŋɡər/" else null,
                reading = reading,
                baseMeaning = baseMeaning,
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = NOW,
            ),
            occurrences = listOf(
                OccurrenceEntity(
                    lexemeId = 0L,
                    lyricLineId = line.lyricLineId,
                    language = language,
                    surface = form,
                    utf16Start = 0,
                    utf16End = form.length.coerceAtMost(line.normalizedText.length),
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = NOW,
                ),
            ),
        )
        lexemeDao.upsertLexemesForVersion(line.trackId, line.versionUuid, listOf(write))
        return lexemeDao.findByExternalUuid(uuid)!!.lexemeId
    }

    private suspend fun seedOccurrenceFor(
        line: LyricLineEntity,
        form: String,
        language: String,
        uuid: String,
    ): Long {
        val existing = lexemeDao.findByExternalUuid(uuid)!!
        val write = LexemeWrite(
            lexeme = existing.copy(
                ipa = existing.ipa,
                reading = existing.reading,
                baseMeaning = existing.baseMeaning,
                meaningSource = existing.meaningSource,
            ),
            occurrences = listOf(
                OccurrenceEntity(
                    lexemeId = 0L,
                    lyricLineId = line.lyricLineId,
                    language = language,
                    surface = form,
                    utf16Start = 0,
                    utf16End = form.length,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = NOW,
                ),
            ),
        )
        lexemeDao.upsertLexemesForVersion(line.trackId, line.versionUuid, listOf(write))
        return lexemeDao.findByExternalUuid(uuid)!!.lexemeId
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val LEXEME_UUID = "77777777-aaaa-bbbb-cccc-444444444444"
    }
}
