package com.lyricautopsy.app.library

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.data.VocabularySenseEntity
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
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.review.observeReviewUserContent
import com.lyricautopsy.app.search.SearchRepositoryImpl
import com.lyricautopsy.app.search.SearchResultKind
import com.lyricautopsy.app.usercontent.FieldOrigin
import com.lyricautopsy.app.usercontent.ImportedLexemeFields
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import com.lyricautopsy.app.usercontent.importedLexemeFields
import com.lyricautopsy.app.usercontent.resolveLexemeFields
import com.lyricautopsy.app.vocabulary.RoomVocabularyDictionaryImportRepository
import com.lyricautopsy.app.vocabulary.VocabularyColumnMapping
import com.lyricautopsy.app.vocabulary.VocabularyDictionaryApplyOutcome
import com.lyricautopsy.app.vocabulary.VocabularyDictionaryRemoveOutcome
import com.lyricautopsy.app.vocabulary.VocabularyImportConfiguration
import com.lyricautopsy.app.vocabulary.VocabularyImportDelimiter
import com.lyricautopsy.app.vocabulary.VocabularyImportUses
import com.lyricautopsy.app.vocabulary.previewVocabularyImport
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 06 device seam over real Room v16: creating an independent lexeme from
 * a dictionary sense stores only confirmed values (including deliberate blanks);
 * sense reorder, dictionary refresh and removal never overwrite that snapshot;
 * edit/reset returns the confirmed creation values; extracted entries keep
 * correction → built-in → imported precedence; and a v4 backup round trip keeps
 * the snapshot, blanks, cue, overrides, preference and default marker.
 */
@RunWith(AndroidJUnit4::class)
class DictionarySenseCreationRepositoryDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val cleanups = mutableListOf<() -> Unit>()

    @After
    fun cleanUp() {
        cleanups.asReversed().forEach { runCatching(it) }
        cleanups.clear()
    }

    @Test
    fun snapshotSurvivesSenseReorderRefreshRemovalEditResetAndReopen() = runBlocking {
        val name = "t06-snapshot-${System.nanoTime()}.db"
        trackDatabases(name)
        var database = openDatabase(name)
        val dictionary = RoomVocabularyDictionaryImportRepository(database)
        importDictionary(
            database,
            "headword,language,pos,meaning,ipa,kana\n" +
                "bank,en,noun,银行,/bæŋk/,\n" +
                "bank,en,verb,河岸,/bæŋk/,\n" +
                "bank,en,noun,存款,/bæŋk/,\n",
        )
        assertNoLearningRecords(database)

        val library = RoomLexemeLibraryRepository(
            database = database,
            now = { 1_000L },
            newExternalUuid = { "uuid-sense-1" },
        )
        val prefill = secondSensePrefill(database, language = "en", headword = "bank")
        assertEquals("en", prefill.language)
        assertEquals("bank", prefill.headword)
        assertEquals("河岸", prefill.meaning)
        assertEquals("verb", prefill.partOfSpeech)
        assertEquals("/bæŋk/", prefill.writtenReading)

        // Confirm edited meaning and deliberately blank POS and reading.
        val created = library.create(
            prefill.toDraft().copy(
                meaning = "河岸（确认）",
                partOfSpeech = "  ",
                writtenReading = "",
                includeInStudyScope = true,
            ),
        ) as LexemeCreationOutcome.Created
        assertEquals("uuid-sense-1", created.externalUuid)
        assertEquals(1, created.recognitionDefault)
        val createdId = created.lexemeId
        assertSnapshot(database, createdId, meaning = "河岸（确认）", pos = null, ipa = null, reading = null)
        assertEquals(listOf(createdId to "FORCE"), preferences(database))
        assertEquals(0, tableCount(database, "occurrences"))
        assertEquals(0, tableCount(database, "review_states"))
        assertEquals(0, tableCount(database, "review_events"))
        assertEquals(0, tableCount(database, "pronunciation_targets"))
        assertEquals(0, tableCount(database, "pronunciation_links"))
        assertEquals(0, tableCount(database, "pronunciation_recordings"))
        assertEquals(0, tableCount(database, "pronunciation_packs"))

        // The created lexeme is its own search identity and review candidate.
        assertSearchHit(database, "bank", createdId, expectedDetail = "河岸（确认）")
        assertTrue(
            database.lexemeDao().observeLexemeEntries(listOf("en"), 10_000L).first()
                .any { it.lexemeId == createdId },
        )
        val sourceSensesBefore = database.vocabularyDictionaryDao().senses("en", "bank")

        // Reorder the imported senses: the snapshot must not depend on senseOrder.
        replaceSenses(
            database,
            "en",
            "bank",
            listOf(
                VocabularySenseEntity("en", "bank", 0, "noun", "存款", "/bæŋk/", null),
                VocabularySenseEntity("en", "bank", 1, "verb", "河岸", "/bæŋk/", null),
                VocabularySenseEntity("en", "bank", 2, "noun", "银行", "/bæŋk/", null),
            ),
        )
        val reordered = database.vocabularyDictionaryDao().senses("en", "bank")
        assertEquals("存款", reordered.first().meaning)
        assertSnapshot(database, createdId, meaning = "河岸（确认）", pos = null, ipa = null, reading = null)

        // Refresh the dictionary: replace the head's senses with changed values.
        replaceSenses(
            database,
            "en",
            "bank",
            listOf(
                VocabularySenseEntity("en", "bank", 0, "noun", "存款（刷新）", "/bæŋk/", null),
                VocabularySenseEntity("en", "bank", 1, "verb", "河岸（刷新）", "/bæŋk/", null),
                VocabularySenseEntity("en", "bank", 2, "noun", "银行（刷新）", "/bæŋk/", null),
            ),
        )
        val refreshed = database.vocabularyDictionaryDao().senses("en", "bank")
        assertTrue(refreshed.any { it.meaning == "河岸（刷新）" })
        assertSnapshot(database, createdId, meaning = "河岸（确认）", pos = null, ipa = null, reading = null)
        assertSearchHit(database, "bank", createdId, expectedDetail = "河岸（确认）")

        // Resolving the created entry with live imported data keeps snapshot and blanks.
        val userContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
        val importedNow = importedLexemeFields(
            database.lexemeDao().observeImportedSenseRows("en", "bank").first(),
        )
        assertTrue(importedNow != null)
        val resolvedSnapshot = resolveStored(database, createdId, userContent, importedNow)
        assertEquals("河岸（确认）", resolvedSnapshot.meaning.value)
        assertEquals(FieldOrigin.LEARNER_CREATED, resolvedSnapshot.meaning.origin)
        assertTrue(resolvedSnapshot.pronunciation.isMissing)
        assertTrue(resolvedSnapshot.partOfSpeech.isMissing)

        // Edit overrides and cue, then reset: only overrides are deleted.
        userContent.setOverride(createdId, UserOverrideField.MEANING, "河岸（编辑）")
        userContent.setOverride(createdId, UserOverrideField.IPA, "/bæŋk əd/")
        assertEquals(
            RecallCueOutcome.Saved(createdId, "河岸提示"),
            library.setRecallCue(createdId, "河岸提示"),
        )
        val edited = resolveStored(database, createdId, userContent, importedNow)
        assertEquals("河岸（编辑）", edited.meaning.value)
        assertEquals(FieldOrigin.USER_CORRECTION, edited.meaning.origin)
        assertEquals("/bæŋk əd/", edited.pronunciation.value)
        assertEquals(FieldOrigin.USER_CORRECTION, edited.pronunciation.origin)
        assertEquals("河岸提示", database.lexemeDao().lexemeById(createdId)?.recallCue)

        userContent.clearOverride(createdId, UserOverrideField.MEANING)
        userContent.clearOverride(createdId, UserOverrideField.IPA)
        val reset = resolveStored(database, createdId, userContent, importedNow)
        assertEquals("河岸（确认）", reset.meaning.value)
        assertEquals(FieldOrigin.LEARNER_CREATED, reset.meaning.origin)
        assertTrue(reset.pronunciation.isMissing)
        assertTrue(reset.partOfSpeech.isMissing)
        assertEquals("河岸提示", database.lexemeDao().lexemeById(createdId)?.recallCue)
        assertTrue(database.userContentDao().overrides().isEmpty())

        // Remove the imported dictionary: snapshot and learning records survive.
        val removal = dictionary.remove("en")
        assertTrue(removal is VocabularyDictionaryRemoveOutcome.Removed)
        assertEquals(0, database.vocabularyDictionaryDao().countEntriesForLanguage("en"))
        assertTrue(database.vocabularyDictionaryDao().senses("en", "bank").isEmpty())
        assertSnapshot(database, createdId, meaning = "河岸（确认）", pos = null, ipa = null, reading = null)
        assertSearchHit(database, "bank", createdId, expectedDetail = "河岸（确认）")
        assertTrue(
            database.lexemeDao().observeLexemeEntries(listOf("en"), 10_000L).first()
                .any { it.lexemeId == createdId },
        )
        val afterRemoval = resolveStored(database, createdId, userContent, imported = null)
        assertEquals("河岸（确认）", afterRemoval.meaning.value)
        assertTrue(afterRemoval.pronunciation.isMissing)
        assertTrue(afterRemoval.partOfSpeech.isMissing)
        assertEquals(sourceSensesBefore.map { it.meaning }.toSet(), setOf("银行", "河岸", "存款"))

        // Refresh guard: dictionary refresh updates extracted rows but not created rows.
        val extractedId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "t06-extracted-peer",
                language = "en",
                normalizedForm = "bank",
                displayForm = "bank",
                partOfSpeech = "noun",
                ipa = "/bæŋk/",
                baseMeaning = "内置释义：银行",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 5L,
                learnerCreated = false,
                recognitionDefault = null,
            ),
        )
        database.lexemeDao().refreshLexemeDictionaryFields(
            lexemeId = extractedId,
            displayForm = "bank",
            partOfSpeech = "noun",
            ipa = "/bæŋk/",
            reading = null,
            baseMeaning = "刷新后的内置释义",
            meaningSource = LexemeProvenance.DICTIONARY.storageKey,
        )
        database.lexemeDao().refreshLexemeDictionaryFields(
            lexemeId = createdId,
            displayForm = "bank",
            partOfSpeech = "noun",
            ipa = "/bæŋk/",
            reading = null,
            baseMeaning = "不应写入",
            meaningSource = LexemeProvenance.DICTIONARY.storageKey,
        )
        assertSnapshot(database, createdId, meaning = "河岸（确认）", pos = null, ipa = null, reading = null)
        assertEquals("刷新后的内置释义", database.lexemeDao().lexemeById(extractedId)?.baseMeaning)

        // Reopen: snapshot, blanks, cue, preference and default marker persist.
        database.close()
        database = openDatabase(name)
        assertSnapshot(database, createdId, meaning = "河岸（确认）", pos = null, ipa = null, reading = null)
        assertEquals(listOf(createdId to "FORCE"), preferences(database))
        assertEquals("河岸提示", database.lexemeDao().lexemeById(createdId)?.recallCue)
        assertEquals(1, database.lexemeDao().lexemeById(createdId)?.recognitionDefault)
        val reopenedContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
        reopenedContent.setOverride(createdId, UserOverrideField.MEANING, "再次编辑")
        assertEquals(
            "再次编辑",
            resolveStored(database, createdId, reopenedContent, imported = null).meaning.value,
        )
        reopenedContent.clearOverride(createdId, UserOverrideField.MEANING)
        val reopenedReset = resolveStored(database, createdId, reopenedContent, imported = null)
        assertEquals("河岸（确认）", reopenedReset.meaning.value)
        assertTrue(reopenedReset.pronunciation.isMissing)
        assertTrue(reopenedReset.partOfSpeech.isMissing)
    }

    @Test
    fun extractedEntriesKeepPrecedenceAndSourceRowsStayReferenceOnly() = runBlocking {
        val name = "t06-extracted-${System.nanoTime()}.db"
        trackDatabases(name)
        val database = openDatabase(name)
        importDictionary(
            database,
            "headword,language,pos,meaning,ipa,kana\n" +
                "bank,en,noun,银行,/bæŋk/,\n" +
                "bank,en,verb,河岸,/bæŋk/,\n" +
                "linger,en,verb,逗留,/ˈlɪŋɡər/,\n",
        )
        val extractedBank = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "t06-extracted-bank",
                language = "en",
                normalizedForm = "bank",
                displayForm = "bank",
                partOfSpeech = "noun",
                ipa = "/bæŋk/",
                baseMeaning = "内置释义：银行",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 5L,
                learnerCreated = false,
                recognitionDefault = 1,
            ),
        )
        val extractedLinger = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "t06-extracted-linger",
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                partOfSpeech = null,
                ipa = null,
                baseMeaning = null,
                meaningSource = null,
                createdAt = 5L,
                learnerCreated = false,
                recognitionDefault = 1,
            ),
        )
        val userContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
        val bankImported = importedLexemeFields(
            database.lexemeDao().observeImportedSenseRows("en", "bank").first(),
        )
        val lingerImported = importedLexemeFields(
            database.lexemeDao().observeImportedSenseRows("en", "linger").first(),
        )

        // Built-in wins over imported; correction wins over both.
        val bankBuiltIn = resolveStored(database, extractedBank, userContent, bankImported)
        assertEquals("内置释义：银行", bankBuiltIn.meaning.value)
        assertEquals(FieldOrigin.BUILT_IN, bankBuiltIn.meaning.origin)
        assertEquals("/bæŋk/", bankBuiltIn.pronunciation.value)
        assertEquals(FieldOrigin.BUILT_IN, bankBuiltIn.pronunciation.origin)
        assertEquals("noun", bankBuiltIn.partOfSpeech.value)
        assertEquals(FieldOrigin.BUILT_IN, bankBuiltIn.partOfSpeech.origin)

        userContent.setOverride(extractedBank, UserOverrideField.MEANING, "我的纠正")
        val bankCorrected = resolveStored(database, extractedBank, userContent, bankImported)
        assertEquals("我的纠正", bankCorrected.meaning.value)
        assertEquals(FieldOrigin.USER_CORRECTION, bankCorrected.meaning.origin)
        assertEquals("内置释义：银行", database.lexemeDao().lexemeById(extractedBank)?.baseMeaning)
        userContent.clearOverride(extractedBank, UserOverrideField.MEANING)
        assertEquals(
            FieldOrigin.BUILT_IN,
            resolveStored(database, extractedBank, userContent, bankImported).meaning.origin,
        )

        // Blank built-in fields fall back to imported data until a correction replaces them.
        val lingerImportedResolved = resolveStored(database, extractedLinger, userContent, lingerImported)
        assertEquals("逗留", lingerImportedResolved.meaning.value)
        assertEquals(FieldOrigin.IMPORTED, lingerImportedResolved.meaning.origin)
        assertEquals("/ˈlɪŋɡər/", lingerImportedResolved.pronunciation.value)
        assertEquals(FieldOrigin.IMPORTED, lingerImportedResolved.pronunciation.origin)
        userContent.setOverride(extractedLinger, UserOverrideField.MEANING, "萦绕")
        val lingerCorrected = resolveStored(database, extractedLinger, userContent, lingerImported)
        assertEquals("萦绕", lingerCorrected.meaning.value)
        assertEquals(FieldOrigin.USER_CORRECTION, lingerCorrected.meaning.origin)
        userContent.clearOverride(extractedLinger, UserOverrideField.MEANING)
        assertEquals(
            FieldOrigin.IMPORTED,
            resolveStored(database, extractedLinger, userContent, lingerImported).meaning.origin,
        )

        // Dictionary removal removes the imported fallback but keeps extracted rows.
        val dictionary = RoomVocabularyDictionaryImportRepository(database)
        assertTrue(dictionary.remove("en") is VocabularyDictionaryRemoveOutcome.Removed)
        val lingerAfterRemoval = resolveStored(database, extractedLinger, userContent, imported = null)
        assertTrue(lingerAfterRemoval.meaning.isMissing)
        assertTrue(lingerAfterRemoval.pronunciation.isMissing)
        assertEquals("内置释义：银行", database.lexemeDao().lexemeById(extractedBank)?.baseMeaning)
        assertEquals("noun", database.lexemeDao().lexemeById(extractedBank)?.partOfSpeech)
        assertEquals(0, tableCount(database, "occurrences"))
        assertEquals(0, tableCount(database, "review_states"))
        assertEquals(0, tableCount(database, "review_events"))
        assertEquals(0, tableCount(database, "pronunciation_targets"))
        assertEquals(0, tableCount(database, "pronunciation_links"))
        assertEquals(0, tableCount(database, "pronunciation_recordings"))
        assertEquals(2, database.lexemeDao().lexemes().size)
        assertTrue(
            database.lexemeDao().lexemes().all { !it.learnerCreated },
        )
    }

    @Test
    fun backupV4RoundTripPreservesSenseSnapshotBlanksOverridesPreferenceAndDefault() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "t06-backup-source-$suffix.db"
        val targetName = "t06-backup-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        importDictionary(
            source,
            "headword,language,pos,meaning,ipa,kana\n" +
                "bank,en,noun,银行,/bæŋk/,\n" +
                "bank,en,verb,河岸,/bæŋk/,\n" +
                "bank,en,noun,存款,/bæŋk/,\n",
        )
        val uuids = ArrayDeque(listOf("uuid-sense-first", "uuid-sense-peer"))
        val library = RoomLexemeLibraryRepository(source, now = { 20L }, newExternalUuid = { uuids.removeFirst() })
        val first = library.create(
            secondSensePrefill(source, "en", "bank").toDraft().copy(
                meaning = "河岸（确认）",
                partOfSpeech = "",
                writtenReading = "",
                recallCue = "河岸提示",
                includeInStudyScope = true,
            ),
        ) as LexemeCreationOutcome.Created
        val peer = library.create(
            firstSensePrefill(source, "en", "bank").toDraft().copy(
                meaning = "银行（独立）",
                includeInStudyScope = false,
            ),
        ) as LexemeCreationOutcome.Created
        assertEquals("uuid-sense-first", first.externalUuid)
        assertEquals("uuid-sense-peer", peer.externalUuid)
        assertEquals(1, first.recognitionDefault)
        assertNull(peer.recognitionDefault)
        val sourceContent = UserContentRepositoryImpl(source.userContentDao(), source.lexemeDao())
        sourceContent.setOverride(first.lexemeId, UserOverrideField.MEANING, "河岸（编辑）")
        sourceContent.setOverride(first.lexemeId, UserOverrideField.IPA, "/bæŋk əd/")

        val packageBytes = assemble(source).packageText.toByteArray(Charsets.UTF_8)
        source.close()

        val target = openDatabase(targetName)
        // A different imported dictionary on the target must not fill restored blanks.
        importDictionary(
            target,
            "headword,language,pos,meaning,ipa,kana\n" +
                "bank,en,verb,目标词典释义,/tɑːɡɪt/,\n",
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

        val restoredFirst = requireNotNull(target.lexemeDao().findByExternalUuid("uuid-sense-first"))
        val restoredPeer = requireNotNull(target.lexemeDao().findByExternalUuid("uuid-sense-peer"))
        assertEquals(1, restoredFirst.recognitionDefault)
        assertNull(restoredPeer.recognitionDefault)
        assertTrue(restoredFirst.learnerCreated)
        assertTrue(restoredPeer.learnerCreated)
        assertEquals("河岸（确认）", restoredFirst.baseMeaning)
        assertNull(restoredFirst.partOfSpeech)
        assertNull(restoredFirst.ipa)
        assertNull(restoredFirst.reading)
        assertEquals("河岸提示", restoredFirst.recallCue)
        assertEquals("银行（独立）", restoredPeer.baseMeaning)
        assertEquals(
            listOf(restoredFirst.lexemeId to "FORCE", restoredPeer.lexemeId to "IGNORE"),
            preferences(target),
        )
        assertEquals(emptyList<Any>(), target.lexemeDao().recognitionDefaultViolations())

        val targetContent = UserContentRepositoryImpl(target.userContentDao(), target.lexemeDao())
        val restoredOverrides = observeReviewUserContent(targetContent, restoredFirst.lexemeId).first()
        assertEquals("河岸（编辑）", restoredOverrides?.meaningOverride)
        assertEquals("/bæŋk əd/", restoredOverrides?.ipaOverride)

        val targetImported = importedLexemeFields(
            target.lexemeDao().observeImportedSenseRows("en", "bank").first(),
        )
        val restoredResolved = resolveStored(target, restoredFirst.lexemeId, targetContent, targetImported)
        assertEquals("河岸（编辑）", restoredResolved.meaning.value)
        assertEquals(FieldOrigin.USER_CORRECTION, restoredResolved.meaning.origin)
        assertEquals("/bæŋk əd/", restoredResolved.pronunciation.value)
        assertEquals(FieldOrigin.USER_CORRECTION, restoredResolved.pronunciation.origin)

        // Reset after restore returns the creation snapshot including its blank POS.
        targetContent.clearOverride(restoredFirst.lexemeId, UserOverrideField.MEANING)
        targetContent.clearOverride(restoredFirst.lexemeId, UserOverrideField.IPA)
        val resetResolved = resolveStored(target, restoredFirst.lexemeId, targetContent, targetImported)
        assertEquals("河岸（确认）", resetResolved.meaning.value)
        assertEquals(FieldOrigin.LEARNER_CREATED, resetResolved.meaning.origin)
        assertTrue(resetResolved.pronunciation.isMissing)
        assertTrue(resetResolved.partOfSpeech.isMissing)
        assertEquals("河岸提示", target.lexemeDao().lexemeById(restoredFirst.lexemeId)?.recallCue)

        // Peer values also ignore target imported data.
        val peerResolved = resolveStored(target, restoredPeer.lexemeId, targetContent, targetImported)
        assertEquals("银行（独立）", peerResolved.meaning.value)
        assertEquals("noun", peerResolved.partOfSpeech.value)
        assertEquals("/bæŋk/", peerResolved.pronunciation.value)
        assertEquals(FieldOrigin.LEARNER_CREATED, peerResolved.partOfSpeech.origin)
        assertEquals(FieldOrigin.LEARNER_CREATED, peerResolved.pronunciation.origin)

        val hits = SearchRepositoryImpl(target.searchDao()).search("bank").first()
            .filter { it.kind == SearchResultKind.LEXEME }
        assertEquals(2, hits.size)
        assertEquals(
            setOf(restoredFirst.lexemeId, restoredPeer.lexemeId),
            hits.mapNotNull { it.lexemeId }.toSet(),
        )
        val firstHit = hits.single { it.lexemeId == restoredFirst.lexemeId }
        assertEquals("河岸（确认）", firstHit.detail)
        assertTrue(
            target.lexemeDao().observeLexemeEntries(listOf("en"), 10_000L).first()
                .any { it.lexemeId == restoredFirst.lexemeId },
        )
        assertEquals(0, tableCount(target, "occurrences"))
        assertEquals(0, tableCount(target, "review_states"))
        assertEquals(0, tableCount(target, "pronunciation_targets"))
        assertEquals(0, tableCount(target, "pronunciation_links"))
        assertEquals(0, tableCount(target, "pronunciation_recordings"))

        // Reopen the restored library: snapshot, blanks, cue, preference and default persist.
        target.close()
        val reopened = openDatabase(targetName)
        val reopenedFirst = requireNotNull(reopened.lexemeDao().findByExternalUuid("uuid-sense-first"))
        assertEquals("河岸（确认）", reopenedFirst.baseMeaning)
        assertNull(reopenedFirst.partOfSpeech)
        assertNull(reopenedFirst.ipa)
        assertEquals("河岸提示", reopenedFirst.recallCue)
        assertEquals(1, reopenedFirst.recognitionDefault)
        assertEquals(
            listOf(restoredFirst.lexemeId to "FORCE", restoredPeer.lexemeId to "IGNORE"),
            preferences(reopened),
        )
    }

    // --- helpers ------------------------------------------------------------

    private suspend fun secondSensePrefill(
        database: LyricAutopsyDatabase,
        language: String,
        headword: String,
    ): NewLexemePrefill = sensePrefill(database, language, headword, importedIndex = 1)

    private suspend fun firstSensePrefill(
        database: LyricAutopsyDatabase,
        language: String,
        headword: String,
    ): NewLexemePrefill = sensePrefill(database, language, headword, importedIndex = 0)

    private suspend fun sensePrefill(
        database: LyricAutopsyDatabase,
        language: String,
        headword: String,
        importedIndex: Int,
    ): NewLexemePrefill {
        val imported = importedLexemeFields(
            database.lexemeDao().observeImportedSenseRows(language, headword).first(),
        )
        val option = dictionarySenseOptions(
            builtIn = builtInLexemeFields(language, headword),
            imported = imported,
        ).single { it.source == LexemeSenseSource.IMPORTED && it.index == importedIndex }
        return option.prefill(language = language, headword = headword)
    }

    private suspend fun resolveStored(
        database: LyricAutopsyDatabase,
        lexemeId: Long,
        userContent: UserContentRepositoryImpl,
        imported: ImportedLexemeFields?,
    ) = run {
        val row = requireNotNull(database.lexemeDao().lexemeById(lexemeId))
        val content = observeReviewUserContent(userContent, lexemeId).first()
        resolveLexemeFields(
            language = row.language,
            builtInMeaning = row.baseMeaning,
            builtInIpa = row.ipa,
            builtInReading = row.reading,
            builtInPartOfSpeech = row.partOfSpeech,
            meaningOverride = content?.meaningOverride,
            ipaOverride = content?.ipaOverride,
            readingOverride = content?.readingOverride,
            imported = imported,
            learnerCreated = row.learnerCreated,
        )
    }

    private suspend fun assertSnapshot(
        database: LyricAutopsyDatabase,
        lexemeId: Long,
        meaning: String?,
        pos: String?,
        ipa: String?,
        reading: String?,
    ) {
        val row = requireNotNull(database.lexemeDao().lexemeById(lexemeId))
        assertTrue(row.learnerCreated)
        assertEquals("bank", row.displayForm)
        assertEquals("bank", row.normalizedForm)
        assertEquals(meaning, row.baseMeaning)
        assertEquals(pos, row.partOfSpeech)
        assertEquals(ipa, row.ipa)
        assertEquals(reading, row.reading)
        assertNull(row.meaningSource)
    }

    private suspend fun assertSearchHit(
        database: LyricAutopsyDatabase,
        query: String,
        lexemeId: Long,
        expectedDetail: String,
    ) {
        val hits = SearchRepositoryImpl(database.searchDao()).search(query).first()
            .filter { it.kind == SearchResultKind.LEXEME }
        assertEquals(listOf(lexemeId), hits.mapNotNull { it.lexemeId })
        assertEquals(expectedDetail, hits.single().detail)
    }

    private suspend fun assertNoLearningRecords(database: LyricAutopsyDatabase) {
        assertEquals(0, database.lexemeDao().lexemes().size)
        assertTrue(preferences(database).isEmpty())
        assertEquals(0, tableCount(database, "occurrences"))
        assertEquals(0, tableCount(database, "review_states"))
        assertEquals(0, tableCount(database, "review_events"))
    }

    private suspend fun replaceSenses(
        database: LyricAutopsyDatabase,
        language: String,
        normalizedForm: String,
        senses: List<VocabularySenseEntity>,
    ) {
        database.withTransaction {
            val dao = database.vocabularyDictionaryDao()
            dao.deleteSenses(language, normalizedForm)
            dao.insertSenses(senses)
        }
    }

    private suspend fun importDictionary(database: LyricAutopsyDatabase, csv: String) {
        val rows = previewVocabularyImport(
            csv,
            VocabularyImportConfiguration(
                delimiter = VocabularyImportDelimiter.CSV,
                hasHeaders = true,
                uses = VocabularyImportUses(dictionary = true, membership = false),
                mapping = VocabularyColumnMapping(
                    headword = 0,
                    language = 1,
                    partOfSpeech = 2,
                    meaning = 3,
                    ipa = 4,
                    kana = 5,
                ),
                defaultLanguage = SupportedLanguage.ENGLISH,
            ),
        ).validRows
        val repository = RoomVocabularyDictionaryImportRepository(database)
        val plan = repository.plan(rows)
        val outcome = repository.apply(plan)
        assertTrue("dictionary import failed: $outcome", outcome is VocabularyDictionaryApplyOutcome.Applied)
    }

    private suspend fun preferences(database: LyricAutopsyDatabase): List<Pair<Long, String>> =
        database.openHelper.readableDatabase.query(
            "SELECT lexemeId, preference FROM lexeme_study_preferences ORDER BY lexemeId ASC",
            emptyArray(),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1))
            }
        }

    private fun tableCount(database: LyricAutopsyDatabase, table: String): Int =
        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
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
            appIdentity = MigrationAppIdentity("1.14.0-v4-ticket06", 1_140L),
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
