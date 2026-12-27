package com.lyricautopsy.app.library

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LanguagePackRepositoryImpl
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PendingLexemeExtractionEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.lexicon.LanguagePackRegistry
import com.lyricautopsy.app.lexicon.LexemeExtractionResult
import com.lyricautopsy.app.lexicon.LexemeExtractionService
import com.lyricautopsy.app.lexicon.RecognitionSource
import com.lyricautopsy.app.lexicon.ReextractionApplyOutcome
import com.lyricautopsy.app.lexicon.ReextractionBatchPreview
import com.lyricautopsy.app.lexicon.ReextractionChangeKind
import com.lyricautopsy.app.lexicon.ReextractionPreviewOutcome
import com.lyricautopsy.app.lexicon.RoomReextractionPreviewSource
import com.lyricautopsy.app.migration.DefaultMigrationImportService
import com.lyricautopsy.app.migration.InMemoryMigrationImportAudioStore
import com.lyricautopsy.app.migration.MigrationAppIdentity
import com.lyricautopsy.app.migration.MigrationAudioExportSource
import com.lyricautopsy.app.migration.MigrationAudioPackager
import com.lyricautopsy.app.migration.MigrationAudioReader
import com.lyricautopsy.app.migration.MigrationGrammarExportSource
import com.lyricautopsy.app.migration.MigrationImportMode
import com.lyricautopsy.app.migration.MigrationImportPrepared
import com.lyricautopsy.app.migration.MigrationImportRead
import com.lyricautopsy.app.migration.MigrationLexemeExport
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
import com.lyricautopsy.app.review.observeReviewUserContent
import com.lyricautopsy.app.search.SearchRepositoryImpl
import com.lyricautopsy.app.search.SearchResultKind
import com.lyricautopsy.app.study.StudyPreference
import com.lyricautopsy.app.usercontent.FieldOrigin
import com.lyricautopsy.app.usercontent.ImportedLexemeFields
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import com.lyricautopsy.app.usercontent.resolveLexemeFields
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 04 device seam over real Room v16 databases: explicit creation writes
 * a fresh identity plus FORCE/IGNORE preference in one transaction, the first
 * peer becomes the group default, edit/reset restores creation snapshots
 * including blanks across reopen and backup round trip, search/review resolve
 * the saved values, and future recognition links to the created entry without
 * rewriting existing lyrics.
 */
@RunWith(AndroidJUnit4::class)
class LexemeCreationRepositoryDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val cleanups = mutableListOf<() -> Unit>()

    @After
    fun cleanUp() {
        cleanups.asReversed().forEach { runCatching(it) }
        cleanups.clear()
    }

    @Test
    fun createSavesFreshIdentityScopeAndFirstDefaultOnlyAcrossReopen() = runBlocking {
        val name = "t04-create-${System.nanoTime()}.db"
        trackDatabases(name)
        var database = openDatabase(name)
        val uuids = ArrayDeque(listOf("uuid-1", "uuid-2", "uuid-3"))
        var now = 1_000L
        val repository = RoomLexemeLibraryRepository(
            database = database,
            now = { now++ },
            newExternalUuid = { uuids.removeFirst() },
        )

        val first = repository.create(
            NewLexemeDraft(
                language = "ja",
                headword = "残って",
                meaning = "留下（て形）",
                partOfSpeech = "动词",
                writtenReading = "のこって",
                recallCue = "歌词里的て形",
                includeInStudyScope = true,
            ),
        ) as LexemeCreationOutcome.Created
        assertEquals("uuid-1", first.externalUuid)
        assertEquals(StudyPreference.FORCE, first.preference)
        assertEquals(1, first.recognitionDefault)
        val firstRow = requireNotNull(database.lexemeDao().lexemeById(first.lexemeId))
        assertEquals("残って", firstRow.displayForm)
        assertEquals("残って", firstRow.normalizedForm)
        assertEquals("留下（て形）", firstRow.baseMeaning)
        assertEquals("动词", firstRow.partOfSpeech)
        assertEquals("のこって", firstRow.reading)
        assertNull(firstRow.ipa)
        assertEquals("歌词里的て形", firstRow.recallCue)
        assertTrue(firstRow.learnerCreated)
        assertNull(firstRow.meaningSource)
        assertEquals(1, firstRow.recognitionDefault)
        assertEquals(1_000L, firstRow.createdAt)

        // Exact duplicate: new UUID, later peer gets NULL marker and IGNORE only for itself.
        val duplicate = repository.create(
            NewLexemeDraft(
                language = "ja",
                headword = "残って",
                includeInStudyScope = false,
            ),
        ) as LexemeCreationOutcome.Created
        assertEquals("uuid-2", duplicate.externalUuid)
        assertNotEquals(first.lexemeId, duplicate.lexemeId)
        assertEquals(StudyPreference.IGNORE, duplicate.preference)
        assertNull(duplicate.recognitionDefault)
        val duplicateRow = requireNotNull(database.lexemeDao().lexemeById(duplicate.lexemeId))
        assertNull(duplicateRow.baseMeaning)
        assertNull(duplicateRow.partOfSpeech)
        assertNull(duplicateRow.reading)
        assertNull(duplicateRow.recallCue)
        assertNull(duplicateRow.recognitionDefault)
        assertTrue(duplicateRow.learnerCreated)
        assertNull(duplicateRow.meaningSource)

        // English phrase: identity lowercases/collapses, IPA goes to ipa only.
        val english = repository.create(
            NewLexemeDraft(
                language = "en",
                headword = "Paper  Moon",
                writtenReading = "/ˈpeɪpər muːn/",
                includeInStudyScope = false,
            ),
        ) as LexemeCreationOutcome.Created
        val englishRow = requireNotNull(database.lexemeDao().lexemeById(english.lexemeId))
        assertEquals("Paper  Moon", englishRow.displayForm)
        assertEquals("paper moon", englishRow.normalizedForm)
        assertEquals("/ˈpeɪpər muːn/", englishRow.ipa)
        assertNull(englishRow.reading)
        assertEquals(1, englishRow.recognitionDefault)

        assertEquals(emptyList<Any>(), database.lexemeDao().recognitionDefaultViolations())
        assertEquals(
            listOf(first.lexemeId to "FORCE", duplicate.lexemeId to "IGNORE", english.lexemeId to "IGNORE"),
            preferences(database),
        )
        assertEquals(3, database.lexemeDao().lexemes().size)

        // Reopen: snapshot, scope, marker and UUID survive.
        database.close()
        database = openDatabase(name)
        val reopened = database.lexemeDao().lexemes().sortedBy { it.lexemeId }
        assertEquals(listOf("uuid-1", "uuid-2", "uuid-3"), reopened.map { it.externalUuid })
        assertEquals(listOf(1, null, 1), reopened.map { it.recognitionDefault })
        assertEquals(
            listOf(first.lexemeId to "FORCE", duplicate.lexemeId to "IGNORE", english.lexemeId to "IGNORE"),
            preferences(database),
        )
        assertEquals(
            "uuid-1",
            database.lexemeDao().findLexeme("ja", "残って")?.externalUuid,
        )
        assertEquals(emptyList<Any>(), database.lexemeDao().recognitionDefaultViolations())
    }

    @Test
    fun invalidDraftsWriteNothingAndConsumeNoIdentity() = runBlocking {
        val name = "t04-invalid-${System.nanoTime()}.db"
        trackDatabases(name)
        val database = openDatabase(name)
        var uuidCalls = 0
        val repository = RoomLexemeLibraryRepository(
            database = database,
            newExternalUuid = {
                uuidCalls++
                "uuid-$uuidCalls"
            },
        )

        val noLanguage = repository.create(NewLexemeDraft(language = "", headword = "残って"))
        assertEquals(
            LexemeCreationOutcome.Invalid(
                NewLexemeValidation(
                    languageError = LexemeCreationPolicy.LANGUAGE_REQUIRED,
                    headwordError = null,
                ),
            ),
            noLanguage,
        )
        val blankHeadword = repository.create(NewLexemeDraft(language = "ja", headword = "   "))
        assertEquals(
            LexemeCreationOutcome.Invalid(
                NewLexemeValidation(
                    languageError = null,
                    headwordError = LexemeCreationPolicy.HEADWORD_REQUIRED,
                ),
            ),
            blankHeadword,
        )
        val unsupported = repository.create(NewLexemeDraft(language = "fr", headword = "bonjour"))
        assertTrue(unsupported is LexemeCreationOutcome.Invalid)

        assertEquals(0, uuidCalls)
        assertTrue(database.lexemeDao().lexemes().isEmpty())
        assertTrue(preferences(database).isEmpty())
        assertTrue(database.lexemeDao().recognitionDefaultViolations().isEmpty())
    }

    @Test
    fun editAndResetRestoreBlankCreationValuesAndRecallCueEditsRowOnly() = runBlocking {
        val name = "t04-edit-${System.nanoTime()}.db"
        trackDatabases(name)
        var database = openDatabase(name)
        val repository = RoomLexemeLibraryRepository(database, now = { 500L }, newExternalUuid = { "uuid-hollow" })
        val created = repository.create(
            NewLexemeDraft(language = "en", headword = "hollow", includeInStudyScope = true),
        ) as LexemeCreationOutcome.Created
        val userContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
        val imported = ImportedLexemeFields(meaning = "导入释义", ipa = "/ɪmˈpɔːrtɪd/", partOfSpeech = "noun")

        suspend fun resolved(database: LyricAutopsyDatabase, override: com.lyricautopsy.app.usercontent.LexemeUserContent?): com.lyricautopsy.app.usercontent.ResolvedLexemeFields {
            val row = requireNotNull(database.lexemeDao().lexemeById(created.lexemeId))
            return resolveLexemeFields(
                language = row.language,
                builtInMeaning = row.baseMeaning,
                builtInIpa = row.ipa,
                builtInReading = row.reading,
                builtInPartOfSpeech = row.partOfSpeech,
                meaningOverride = override?.meaningOverride,
                ipaOverride = override?.ipaOverride,
                readingOverride = override?.readingOverride,
                imported = imported,
                learnerCreated = row.learnerCreated,
            )
        }

        // Blank creation values stay missing even with imported dictionary data.
        assertTrue(resolved(database, null).meaning.isMissing)
        assertTrue(resolved(database, null).pronunciation.isMissing)
        assertTrue(resolved(database, null).partOfSpeech.isMissing)

        userContent.setOverride(created.lexemeId, UserOverrideField.MEANING, "空心的")
        userContent.setOverride(created.lexemeId, UserOverrideField.IPA, "/ˈhɑːloʊ/")
        val edited = requireNotNull(contentOf(userContent, created.lexemeId))
        val corrected = resolved(database, edited)
        assertEquals("空心的", corrected.meaning.value)
        assertEquals(FieldOrigin.USER_CORRECTION, corrected.meaning.origin)
        assertEquals("/ˈhɑːloʊ/", corrected.pronunciation.value)
        assertEquals(FieldOrigin.USER_CORRECTION, corrected.pronunciation.origin)

        // Recall cue edits the lexeme row; blank clears it.
        val cueSaved = repository.setRecallCue(created.lexemeId, " 记忆中的空壳 ")
        assertEquals(RecallCueOutcome.Saved(created.lexemeId, "记忆中的空壳"), cueSaved)
        assertEquals(
            "记忆中的空壳",
            requireNotNull(database.lexemeDao().lexemeById(created.lexemeId)).recallCue,
        )
        assertEquals(
            RecallCueOutcome.Saved(created.lexemeId, null),
            repository.setRecallCue(created.lexemeId, "   "),
        )
        assertNull(requireNotNull(database.lexemeDao().lexemeById(created.lexemeId)).recallCue)

        // Reset deletes the overrides and restores the confirmed blanks.
        userContent.clearOverride(created.lexemeId, UserOverrideField.MEANING)
        userContent.clearOverride(created.lexemeId, UserOverrideField.IPA)
        val reset = resolved(database, contentOf(userContent, created.lexemeId))
        assertTrue(reset.meaning.isMissing)
        assertTrue(reset.pronunciation.isMissing)
        assertTrue(reset.partOfSpeech.isMissing)
        assertTrue(database.userContentDao().overrides().isEmpty())
        val rowAfterReset = requireNotNull(database.lexemeDao().lexemeById(created.lexemeId))
        assertNull(rowAfterReset.baseMeaning)
        assertNull(rowAfterReset.ipa)
        assertTrue(rowAfterReset.learnerCreated)

        // Reopen and repeat the edit/reset cycle: the snapshot is still intact.
        database.close()
        database = openDatabase(name)
        val reopenedContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
        reopenedContent.setOverride(created.lexemeId, UserOverrideField.MEANING, "再次编辑")
        assertEquals("再次编辑", resolved(database, contentOf(reopenedContent, created.lexemeId)).meaning.value)
        reopenedContent.clearOverride(created.lexemeId, UserOverrideField.MEANING)
        assertTrue(resolved(database, contentOf(reopenedContent, created.lexemeId)).meaning.isMissing)

        // Extracted lexemes keep their existing correction/reset behavior.
        val extractedId = database.lexemeDao().insertLexeme(
            com.lyricautopsy.app.data.LexemeEntity(
                externalUuid = "extracted-linger",
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                partOfSpeech = "verb",
                ipa = "/ˈlɪŋɡər/",
                baseMeaning = "逗留；萦绕不去",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 10L,
            ),
        )
        // Ticket 07: an extracted lexeme may store its own cue; its created peer is untouched.
        val reopenedRepository = RoomLexemeLibraryRepository(
            database,
            now = { 500L },
            newExternalUuid = { "uuid-unused" },
        )
        assertEquals(
            RecallCueOutcome.Saved(extractedId, "cue"),
            reopenedRepository.setRecallCue(extractedId, "  cue  "),
        )
        assertEquals("cue", requireNotNull(database.lexemeDao().lexemeById(extractedId)).recallCue)
        assertNull(requireNotNull(database.lexemeDao().lexemeById(created.lexemeId)).recallCue)
        reopenedContent.setOverride(extractedId, UserOverrideField.MEANING, "久久不散")
        val extractedResolved = resolveLexemeFields(
            language = "en",
            builtInMeaning = "逗留；萦绕不去",
            builtInIpa = "/ˈlɪŋɡər/",
            builtInReading = null,
            builtInPartOfSpeech = "verb",
            meaningOverride = contentOf(reopenedContent, extractedId)?.meaningOverride,
            ipaOverride = null,
            readingOverride = null,
        )
        assertEquals("久久不散", extractedResolved.meaning.value)
        reopenedContent.clearOverride(extractedId, UserOverrideField.MEANING)
        val extractedReset = resolveLexemeFields(
            language = "en",
            builtInMeaning = "逗留；萦绕不去",
            builtInIpa = "/ˈlɪŋɡər/",
            builtInReading = null,
            builtInPartOfSpeech = "verb",
            meaningOverride = contentOf(reopenedContent, extractedId)?.meaningOverride,
            ipaOverride = null,
            readingOverride = null,
        )
        assertEquals("逗留；萦绕不去", extractedReset.meaning.value)
        assertEquals(FieldOrigin.BUILT_IN, extractedReset.meaning.origin)
    }

    @Test
    fun searchReturnsEachCreatedIdentityOnceAndNeverBorrowsImportedValuesForBlanks() = runBlocking {
        val name = "t04-search-${System.nanoTime()}.db"
        trackDatabases(name)
        val database = openDatabase(name)
        val uuid = ArrayDeque(listOf("uuid-sei-1", "uuid-sei-2", "uuid-sei-blank"))
        val repository = RoomLexemeLibraryRepository(database, now = { 10L }, newExternalUuid = { uuid.removeFirst() })
        val dictionary = database.vocabularyDictionaryDao()
        dictionary.insertEntry(VocabularyEntryEntity("ja", "生", "生", "せい"))
        dictionary.insertSenses(
            listOf(VocabularySenseEntity("ja", "生", 0, "noun", "导入释义", null, "せい")),
        )

        val first = repository.create(
            NewLexemeDraft(language = "ja", headword = "生", meaning = "生命", writtenReading = "せい"),
        ) as LexemeCreationOutcome.Created
        val second = repository.create(
            NewLexemeDraft(language = "ja", headword = "生", meaning = "生的", writtenReading = "なま"),
        ) as LexemeCreationOutcome.Created
        val blank = repository.create(
            NewLexemeDraft(language = "ja", headword = "生"),
        ) as LexemeCreationOutcome.Created

        val search = SearchRepositoryImpl(database.searchDao())
        val hits = search.search("生").first().filter { it.kind == SearchResultKind.LEXEME }
        assertEquals(3, hits.size)
        assertEquals(3, hits.mapNotNull { it.lexemeId }.distinct().size)
        assertEquals(setOf(first.lexemeId, second.lexemeId, blank.lexemeId), hits.mapNotNull { it.lexemeId }.toSet())
        val blankHit = hits.single { it.lexemeId == blank.lexemeId }
        // Blank creation fields stay blank; imported dictionary values are not a fallback.
        assertEquals("词条", blankHit.detail)
        assertEquals("生", blankHit.title)
        val secondHit = hits.single { it.lexemeId == second.lexemeId }
        assertTrue(secondHit.title.contains("なま"))
        assertTrue(secondHit.detail.contains("生的"))

        // Editing one identity never changes its peer and search follows the override.
        val userContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
        userContent.setOverride(second.lexemeId, UserOverrideField.MEANING, "生命（编辑）")
        val editedHits = search.search("编辑").first().filter { it.kind == SearchResultKind.LEXEME }
        assertEquals(listOf(second.lexemeId), editedHits.mapNotNull { it.lexemeId })
        assertEquals("生命", requireNotNull(database.lexemeDao().lexemeById(first.lexemeId)).baseMeaning)
        userContent.clearOverride(second.lexemeId, UserOverrideField.MEANING)
        assertTrue(search.search("编辑").first().none { it.kind == SearchResultKind.LEXEME })
        val resetHit = search.search("生").first().single {
            it.kind == SearchResultKind.LEXEME && it.lexemeId == second.lexemeId
        }
        assertTrue(resetHit.detail.contains("生的"))
    }

    @Test
    fun backupRoundTripPreservesCreationSnapshotCueOverridesPreferenceAndDefault() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "t04-backup-source-$suffix.db"
        val targetName = "t04-backup-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        val uuids = ArrayDeque(listOf("uuid-created-a", "uuid-created-b"))
        val repository = RoomLexemeLibraryRepository(source, now = { 20L }, newExternalUuid = { uuids.removeFirst() })
        val first = repository.create(
            NewLexemeDraft(
                language = "ja",
                headword = "残って",
                meaning = "留下（て形）",
                partOfSpeech = "动词",
                writtenReading = "のこって",
                recallCue = "歌词里的て形",
                includeInStudyScope = true,
            ),
        ) as LexemeCreationOutcome.Created
        val second = repository.create(
            NewLexemeDraft(language = "ja", headword = "残って", includeInStudyScope = false),
        ) as LexemeCreationOutcome.Created
        val sourceContent = UserContentRepositoryImpl(source.userContentDao(), source.lexemeDao())
        sourceContent.setOverride(first.lexemeId, UserOverrideField.MEANING, "留下的て形")
        sourceContent.setOverride(first.lexemeId, UserOverrideField.READING, "のこって（改）")

        val packageBytes = assemble(source).packageText.toByteArray(Charsets.UTF_8)
        source.close()

        val target = openDatabase(targetName)
        // Imported data exists on the target; created blanks must still not borrow it.
        target.vocabularyDictionaryDao().insertEntry(VocabularyEntryEntity("ja", "残って", "残って", "のこって"))
        target.vocabularyDictionaryDao().insertSenses(
            listOf(VocabularySenseEntity("ja", "残って", 0, "动词", "导入释义", null, "のこって")),
        )
        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val read = service.preview { ByteArrayInputStream(packageBytes) } as? MigrationImportRead.Ready
            ?: throw AssertionError("v4 preview rejected")
        assertFalse(read.preview.isBlocked)
        val result = service.confirm(
            MigrationImportPrepared(read) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.MERGE,
        )
        assertEquals(2, result.insertedLexemes)

        val dao = target.lexemeDao()
        val restoredFirst = requireNotNull(dao.findByExternalUuid("uuid-created-a"))
        val restoredSecond = requireNotNull(dao.findByExternalUuid("uuid-created-b"))
        assertEquals(1, restoredFirst.recognitionDefault)
        assertNull(restoredSecond.recognitionDefault)
        assertTrue(restoredFirst.learnerCreated)
        assertTrue(restoredSecond.learnerCreated)
        assertEquals("留下（て形）", restoredFirst.baseMeaning)
        assertEquals("动词", restoredFirst.partOfSpeech)
        assertEquals("のこって", restoredFirst.reading)
        assertEquals("歌词里的て形", restoredFirst.recallCue)
        assertNull(restoredSecond.baseMeaning)
        assertNull(restoredSecond.partOfSpeech)
        assertNull(restoredSecond.reading)
        assertNull(restoredSecond.recallCue)
        assertEquals(
            listOf(restoredFirst.lexemeId to "FORCE", restoredSecond.lexemeId to "IGNORE"),
            preferences(target),
        )
        assertEquals(emptyList<Any>(), dao.recognitionDefaultViolations())
        assertEquals("uuid-created-a", dao.findLexeme("ja", "残って")?.externalUuid)

        val targetContent = UserContentRepositoryImpl(target.userContentDao(), target.lexemeDao())
        val restoredOverrides = requireNotNull(contentOf(targetContent, restoredFirst.lexemeId))
        assertEquals("留下的て形", restoredOverrides.meaningOverride)
        assertEquals("のこって（改）", restoredOverrides.readingOverride)
        val imported = ImportedLexemeFields(meaning = "导入释义", reading = "のこって")
        val firstResolved = resolveLexemeFields(
            language = "ja",
            builtInMeaning = restoredFirst.baseMeaning,
            builtInIpa = restoredFirst.ipa,
            builtInReading = restoredFirst.reading,
            builtInPartOfSpeech = restoredFirst.partOfSpeech,
            meaningOverride = restoredOverrides.meaningOverride,
            ipaOverride = restoredOverrides.ipaOverride,
            readingOverride = restoredOverrides.readingOverride,
            imported = imported,
            learnerCreated = true,
        )
        assertEquals("留下的て形", firstResolved.meaning.value)
        assertEquals("のこって（改）", firstResolved.pronunciation.value)
        val secondResolved = resolveLexemeFields(
            language = "ja",
            builtInMeaning = restoredSecond.baseMeaning,
            builtInIpa = restoredSecond.ipa,
            builtInReading = restoredSecond.reading,
            builtInPartOfSpeech = restoredSecond.partOfSpeech,
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = null,
            imported = imported,
            learnerCreated = true,
        )
        assertTrue(secondResolved.meaning.isMissing)
        assertTrue(secondResolved.pronunciation.isMissing)

        // Reset after restore returns to the confirmed creation snapshot.
        targetContent.clearOverride(restoredFirst.lexemeId, UserOverrideField.MEANING)
        targetContent.clearOverride(restoredFirst.lexemeId, UserOverrideField.READING)
        val resetContent = contentOf(targetContent, restoredFirst.lexemeId)
        val resetResolved = resolveLexemeFields(
            language = "ja",
            builtInMeaning = restoredFirst.baseMeaning,
            builtInIpa = restoredFirst.ipa,
            builtInReading = restoredFirst.reading,
            builtInPartOfSpeech = restoredFirst.partOfSpeech,
            meaningOverride = resetContent?.meaningOverride,
            ipaOverride = resetContent?.ipaOverride,
            readingOverride = resetContent?.readingOverride,
            imported = imported,
            learnerCreated = true,
        )
        assertEquals("留下（て形）", resetResolved.meaning.value)
        assertEquals("のこって", resetResolved.pronunciation.value)
        assertEquals(FieldOrigin.LEARNER_CREATED, resetResolved.meaning.origin)

        // Search on the restored library finds both identities once.
        val hits = SearchRepositoryImpl(target.searchDao()).search("残って").first()
            .filter { it.kind == SearchResultKind.LEXEME }
        assertEquals(2, hits.size)
        assertEquals(
            setOf(restoredFirst.lexemeId, restoredSecond.lexemeId),
            hits.mapNotNull { it.lexemeId }.toSet(),
        )

        // Reopen the restored database: snapshot, overrides and preference persist.
        target.close()
        val reopened = openDatabase(targetName)
        assertEquals("留下（て形）", reopened.lexemeDao().findByExternalUuid("uuid-created-a")?.baseMeaning)
        assertEquals(
            listOf(restoredFirst.lexemeId to "FORCE", restoredSecond.lexemeId to "IGNORE"),
            preferences(reopened),
        )
    }

    @Test
    fun futureRecognitionLinksCreatedLexemeAndRespectsDefaultAndManualLinks() = runBlocking {
        val name = "t04-recognition-${System.nanoTime()}.db"
        trackDatabases(name)
        val database = openDatabase(name)
        val lexemeDao: LexemeDao = database.lexemeDao()
        val packDao = database.languagePackDao()
        val service = LexemeExtractionService(
            lexemeDao = lexemeDao,
            languagePackRepository = LanguagePackRepositoryImpl(packDao),
            registry = LanguagePackRegistry(),
        )
        val reextraction = RoomReextractionPreviewSource(
            database = database,
            languagePackRepository = LanguagePackRepositoryImpl(packDao),
            registry = LanguagePackRegistry(),
        )

        // Existing song is extracted once; later creation must not rewrite it.
        val existingTrack = seedSong(database, "t04-existing", "ja", listOf("残って待つ"))
        val existingVersion = requireNotNull(database.trackDao().activeVersionUuidFor(existingTrack))
        service.extractTrack(existingTrack, existingVersion) as LexemeExtractionResult.Extracted
        val existingOccurrences = lexemeDao.occurrences()
        val existingLexemes = lexemeDao.lexemes()
        val existingLine = lexemeDao.lyricLinesForVersion(existingTrack, existingVersion).single()

        var createdUuidCounter = 0
        val repository = RoomLexemeLibraryRepository(
            database,
            now = { 50L },
            newExternalUuid = {
                createdUuidCounter++
                "uuid-created-$createdUuidCounter"
            },
        )
        val first = repository.create(
            NewLexemeDraft(
                language = "ja",
                headword = "残って",
                meaning = "留下（て形）",
                writtenReading = "のこって",
                includeInStudyScope = true,
            ),
        ) as LexemeCreationOutcome.Created
        val peer = repository.create(
            NewLexemeDraft(
                language = "ja",
                headword = "残って",
                meaning = "同形词条",
                includeInStudyScope = false,
            ),
        ) as LexemeCreationOutcome.Created
        assertEquals(1, first.recognitionDefault)
        assertNull(peer.recognitionDefault)
        assertEquals(existingOccurrences, lexemeDao.occurrences())
        assertEquals(
            existingLexemes,
            lexemeDao.lexemes().filter { it.externalUuid != first.externalUuid && it.externalUuid != peer.externalUuid },
        )

        // A new song finds the saved literal headword and links to the default identity.
        val newTrack = seedSong(database, "t04-new", "ja", listOf("残って待つ"))
        val newVersion = requireNotNull(database.trackDao().activeVersionUuidFor(newTrack))
        lexemeDao.insertPendingExtractions(listOf(PendingLexemeExtractionEntity(newVersion, "ja")))
        val pass = service.finishInitialPass(newTrack, newVersion) as LexemeExtractionResult.Extracted
        assertTrue(pass.occurrenceCount > 0)
        val newLine = lexemeDao.lyricLinesForVersion(newTrack, newVersion).single()
        val newOccurrences = lexemeDao.occurrencesForLine(newLine.lyricLineId)
        val linked = newOccurrences.single { it.surface == "残って" }
        assertEquals(first.lexemeId, linked.lexemeId)
        assertNull(linked.contextualMeaning)
        assertNull(linked.provenance)
        assertEquals(2, lexemeDao.lexemesForHeadword("ja", "残って").size)
        assertTrue(lexemeDao.occurrencesForLine(existingLine.lyricLineId).isNotEmpty())
        assertEquals(
            existingOccurrences,
            lexemeDao.occurrences().filter { it.lyricLineId == existingLine.lyricLineId },
        )

        // A created duplicate of a built-in head becomes the designated default.
        val builtIn = repository.create(
            NewLexemeDraft(language = "ja", headword = "心", meaning = "自建的心", includeInStudyScope = true),
        ) as LexemeCreationOutcome.Created
        assertEquals(1, builtIn.recognitionDefault)
        val heartTrack = seedSong(database, "t04-heart", "ja", listOf("心に残る"))
        val heartVersion = requireNotNull(database.trackDao().activeVersionUuidFor(heartTrack))
        lexemeDao.insertPendingExtractions(listOf(PendingLexemeExtractionEntity(heartVersion, "ja")))
        service.finishInitialPass(heartTrack, heartVersion) as LexemeExtractionResult.Extracted
        val heartLine = lexemeDao.lyricLinesForVersion(heartTrack, heartVersion).single()
        val heartOccurrence = lexemeDao.occurrencesForLine(heartLine.lyricLineId).single { it.surface == "心" }
        assertEquals(builtIn.lexemeId, heartOccurrence.lexemeId)
        assertEquals(1, lexemeDao.lexemesForHeadword("ja", "心").size)
        val builtInRow = requireNotNull(lexemeDao.lexemeById(builtIn.lexemeId))
        assertEquals("自建的心", builtInRow.baseMeaning)
        assertTrue(builtInRow.learnerCreated)

        // Re-extraction preview finds the created headword and protects manual links.
        val preview = (reextraction.preview(existingTrack, existingVersion) as ReextractionPreviewOutcome.Ready).preview
        val replacement = preview.changes.single {
            it.kind == ReextractionChangeKind.REPLACEMENT &&
                it.proposed?.normalizedForm == "残って" &&
                it.before?.normalizedForm == "残る"
        }
        assertEquals(RecognitionSource.LEARNER_CREATED, replacement.proposed?.source)
        val originalOccurrence = existingOccurrences.single {
            it.lyricLineId == existingLine.lyricLineId && it.surface == "残って"
        }
        database.openHelper.writableDatabase.execSQL(
            "UPDATE occurrences SET manuallyAssigned = 1 WHERE id = ${originalOccurrence.occurrenceId}",
        )
        val manualPreview = (reextraction.preview(existingTrack, existingVersion) as ReextractionPreviewOutcome.Ready).preview
        assertTrue(
            manualPreview.changes.none {
                it.before?.occurrenceId == originalOccurrence.occurrenceId &&
                    (it.kind == ReextractionChangeKind.REPLACEMENT || it.kind == ReextractionChangeKind.REMOVAL)
            },
        )
        assertTrue(
            manualPreview.changes.any {
                it.before?.occurrenceId == originalOccurrence.occurrenceId &&
                    it.kind == ReextractionChangeKind.UNRESOLVED_OVERLAP
            },
        )
        assertEquals(
            originalOccurrence.lexemeId,
            lexemeDao.occurrences().single { it.occurrenceId == originalOccurrence.occurrenceId }.lexemeId,
        )
        val manualApply = reextraction.apply(ReextractionBatchPreview(listOf(manualPreview)))
        assertTrue(manualApply is ReextractionApplyOutcome.Applied)
        assertEquals(
            originalOccurrence.lexemeId,
            lexemeDao.occurrences().single { it.occurrenceId == originalOccurrence.occurrenceId }.lexemeId,
        )

        // Without the manual marker, confirming re-extraction moves only that position.
        database.openHelper.writableDatabase.execSQL(
            "UPDATE occurrences SET manuallyAssigned = 0 WHERE id = ${originalOccurrence.occurrenceId}",
        )
        val confirmedPreview = (reextraction.preview(existingTrack, existingVersion) as ReextractionPreviewOutcome.Ready).preview
        val apply = reextraction.apply(ReextractionBatchPreview(listOf(confirmedPreview)))
        assertTrue(apply is ReextractionApplyOutcome.Applied)
        val moved = lexemeDao.occurrencesForLine(existingLine.lyricLineId).single { it.surface == "残って" }
        assertEquals(first.lexemeId, moved.lexemeId)
        assertEquals("残って待つ", lexemeDao.lyricLinesForVersion(existingTrack, existingVersion).single().normalizedText)
        assertEquals(
            existingLexemes.filter { it.normalizedForm == "待つ" }.map { it.lexemeId },
            lexemeDao.occurrencesForLine(existingLine.lyricLineId).filter { it.surface == "待つ" }.map { it.lexemeId },
        )
        assertEquals(2, lexemeDao.lexemesForHeadword("ja", "残って").size)
        assertEquals(emptyList<Any>(), lexemeDao.recognitionDefaultViolations())
    }

    // --- helpers ------------------------------------------------------------

    private suspend fun contentOf(
        repository: UserContentRepositoryImpl,
        lexemeId: Long,
    ): com.lyricautopsy.app.usercontent.LexemeUserContent? =
        observeReviewUserContent(repository, lexemeId).first()

    private suspend fun preferences(database: LyricAutopsyDatabase): List<Pair<Long, String>> =
        database.openHelper.readableDatabase.query(
            "SELECT lexemeId, preference FROM lexeme_study_preferences ORDER BY lexemeId ASC",
            emptyArray(),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1))
            }
        }

    private suspend fun seedSong(
        database: LyricAutopsyDatabase,
        externalUuid: String,
        language: String,
        lines: List<String>,
    ): Long {
        val trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = externalUuid,
                title = "Ticket 04 fixture",
                artist = "Fixture",
                durationMs = 40_000L,
                primaryLanguage = language,
                isMixedLanguage = false,
                sourceFingerprint = "fp-$externalUuid",
                createdAt = 1_700_000_000_000L,
            ),
        )
        val versionUuid = requireNotNull(database.trackDao().activeVersionUuidFor(trackId))
        database.trackDao().insertLyricLinesForVersion(
            trackId,
            versionUuid,
            lines.mapIndexed { index, text ->
                LyricLineEntity(
                    trackId = trackId,
                    versionUuid = versionUuid,
                    lineOrder = index + 1,
                    rawStartTimeMs = 1_000L * (index + 1),
                    rawEndTimeMs = null,
                    rawLineNumber = index + 1,
                    rawText = text,
                    startTimeMs = 1_000L * (index + 1),
                    endTimeMs = 1_000L * (index + 2),
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = text,
                    language = language,
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = "$language|$text|${index + 1}",
                )
            },
        )
        return trackId
    }

    private suspend fun assemble(database: LyricAutopsyDatabase): MigrationPackageAssembly {
        val packager = MigrationAudioPackager(
            source = RoomMigrationAudioExportSource(database.migrationAudioExportDao()),
            reader = object : MigrationAudioReader {
                override fun displayName(locator: String): String? = null
                override fun byteSize(locator: String): Long? = null
                override fun open(locator: String): InputStream? = null
            },
        )
        val result = MigrationPackageAssembler(
            tracks = RoomMigrationTrackExportSource(database.migrationTrackExportDao()),
            lexemes = RoomMigrationLexemeExportSource(database.migrationLexemeExportDao()),
            userContent = RoomMigrationUserContentExportSource(
                database.migrationUserContentExportDao(),
            ),
            review = RoomMigrationReviewExportSource(database.migrationReviewExportDao()),
            grammar = RoomMigrationGrammarExportSource(database.migrationGrammarExportDao()),
            audio = packager,
            appIdentity = MigrationAppIdentity("1.14.0-v4-ticket04", 1_140L),
            now = { 1_700_000_000_000L },
            practiceClips = RoomMigrationPracticeClipExportSource(
                database.migrationPracticeClipExportDao(),
            ),
            vocabulary = RoomMigrationVocabularyExportSource(
                database.migrationVocabularyExportDao(),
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
