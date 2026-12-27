package com.lyricautopsy.app.migration

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricVersionEntity
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLyricStateEntity
import com.lyricautopsy.app.data.UserLexemeContentEntity
import com.lyricautopsy.app.data.UserOverrideEntity
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.study.ScopeMode
import com.lyricautopsy.app.study.StudyPreference
import com.lyricautopsy.app.vocabulary.RoomVocabularyDictionaryImportRepository
import com.lyricautopsy.app.vocabulary.VocabularyValidRow
import com.lyricautopsy.app.vocabulary.vocabularySearchKey
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 22 device seam: full and reduced v3 packages restore on a clean or
 * populated Room library through both MERGE and REPLACE, including dictionary
 * management after restore, stale preview rejection and failure rollback.
 */
@RunWith(AndroidJUnit4::class)
class MigrationV3RestoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val cleanups = mutableListOf<() -> Unit>()

    @After
    fun cleanUp() {
        cleanups.asReversed().forEach { runCatching(it) }
        cleanups.clear()
    }

    @Test
    fun fullV3RestoreOnCleanDeviceSurvivesReopenAndAllowsDictionaryUpdateAndRemoval() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "v3-clean-source-$suffix.db"
        val targetName = "v3-clean-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        val enLexemeId = seedSource(source)
        val packageBytes = assemble(source, includeDictionaries = true).packageText
            .toByteArray(Charsets.UTF_8)
        source.close()

        val target = openDatabase(targetName)
        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val read = service.preview { ByteArrayInputStream(packageBytes) }
        val ready = read as? MigrationImportRead.Ready
            ?: throw AssertionError("v3 package rejected: ${(read as MigrationImportRead.Rejected).reason}")
        assertEquals(MIGRATION_PACKAGE_SCHEMA_VERSION, ready.preview.schemaVersion)
        assertFalse(ready.preview.isBlocked)
        assertEquals(3, ready.preview.summary.vocabularyEntries)
        assertEquals(4, ready.preview.summary.vocabularyMemberships)
        assertEquals(3, ready.preview.summary.studyPreferences)
        assertEquals(2, ready.preview.summary.vocabularySettings)

        val result = service.confirm(
            MigrationImportPrepared(ready) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.MERGE,
        )
        assertEquals(1, result.insertedTracks)
        assertEquals(3, result.insertedLexemes)

        target.close()
        val reopened = openDatabase(targetName)

        // Song, versions, active choice and attached clip survive with their identities.
        assertEquals(
            listOf(listOf(V2, "1")),
            rows(
                reopened,
                "SELECT s.activeVersionUuid, s.showTranslations FROM track_lyric_state s " +
                    "JOIN tracks t ON t.id = s.trackId WHERE t.externalUuid = ?",
                SOURCE_SONG,
            ),
        )
        assertEquals(
            listOf(listOf(V1, "1"), listOf(V2, "1")),
            rows(
                reopened,
                "SELECT v.versionUuid, COUNT(ll.id) FROM lyric_versions v " +
                    "JOIN tracks t ON t.id = v.trackId LEFT JOIN lyric_lines ll ON ll.versionUuid = v.versionUuid " +
                    "WHERE t.externalUuid = ? GROUP BY v.versionUuid ORDER BY v.versionUuid",
                SOURCE_SONG,
            ),
        )
        assertEquals(
            listOf(listOf("clip-v3", V2, "lex-en-1", "22")),
            rows(
                reopened,
                "SELECT c.externalUuid, ll.versionUuid, l.externalUuid, o.utf16Start " +
                    "FROM practice_clips c JOIN tracks t ON t.id = c.trackId " +
                    "JOIN lyric_lines ll ON ll.id = c.lyricLineId " +
                    "JOIN occurrences o ON o.id = c.occurrenceId JOIN lexemes l ON l.id = o.lexemeId " +
                    "WHERE t.externalUuid = ?",
                SOURCE_SONG,
            ),
        )
        // Learner data: notes, review dates and meaning/IPA/reading corrections.
        assertEquals(
            listOf(listOf("源笔记", "LEARNING", "1700000000600")),
            rows(
                reopened,
                "SELECT c.note, c.familiarity, c.updatedAt FROM user_lexeme_content c " +
                    "JOIN lexemes l ON l.id = c.lexemeId WHERE l.externalUuid = 'lex-en-1'",
            ),
        )
        assertEquals(
            listOf(listOf("KNOW", "1700000000500", "1700086500000", "3")),
            rows(
                reopened,
                "SELECT lastRating, lastReviewedAt, dueAt, reviewCount FROM review_states rs " +
                    "JOIN lexemes l ON l.id = rs.lexemeId WHERE l.externalUuid = 'lex-en-1'",
            ),
        )
        assertEquals(
            listOf(
                listOf("IPA", "/ˈlɪŋɡə/"),
                listOf("MEANING", "源释义"),
            ),
            rows(
                reopened,
                "SELECT o.field, o.value FROM user_overrides o JOIN lexemes l ON l.id = o.lexemeId " +
                    "WHERE l.externalUuid = 'lex-en-1' ORDER BY o.field",
            ),
        )
        assertEquals(
            listOf(listOf("READING", "のこる")),
            rows(
                reopened,
                "SELECT o.field, o.value FROM user_overrides o JOIN lexemes l ON l.id = o.lexemeId " +
                    "WHERE l.externalUuid = 'lex-ja-1'",
            ),
        )
        // Imported dictionary, ordered senses, rebuilt search keys, groups and scope.
        assertEquals(
            listOf(
                listOf("en", "happy", "happy", "happy", "0"),
                listOf("en", "linger", "linger", "linger", "2"),
                listOf("ja", "残る", "残る", "残る", "1"),
            ),
            rows(
                reopened,
                "SELECT e.language, e.normalizedForm, e.displayForm, e.searchKey, " +
                    "(SELECT COUNT(*) FROM vocabulary_senses s WHERE s.language = e.language " +
                    "AND s.normalizedForm = e.normalizedForm) FROM vocabulary_entries e " +
                    "ORDER BY e.language, e.normalizedForm",
            ),
        )
        assertEquals(
            listOf(
                listOf("en", "linger", "0", "verb", "停留", "/ˈlɪŋɡər/", null),
                listOf("en", "linger", "1", "noun", "逗留", null, null),
                listOf("ja", "残る", "0", "verb", "留下", null, "のこる"),
            ),
            rows(
                reopened,
                "SELECT language, normalizedForm, senseOrder, partOfSpeech, meaning, ipa, reading " +
                    "FROM vocabulary_senses ORDER BY language, normalizedForm, senseOrder",
            ),
        )
        assertEquals(
            listOf(
                listOf("en", "cet4", "CET-4", "0"),
                listOf("en", "ielts", "IELTS", "1"),
                listOf("ja", "n5", "N5", "1"),
            ),
            rows(
                reopened,
                "SELECT language, groupKey, displayName, selected FROM vocabulary_groups " +
                    "ORDER BY language, groupKey",
            ),
        )
        assertEquals(
            listOf(
                listOf("en", "cet4", "happy"),
                listOf("en", "ielts", "happy"),
                listOf("en", "ielts", "linger"),
                listOf("ja", "n5", "残る"),
            ),
            rows(
                reopened,
                "SELECT language, groupKey, normalizedForm FROM vocabulary_memberships " +
                    "ORDER BY language, groupKey, normalizedForm",
            ),
        )
        assertEquals(
            listOf(
                listOf("en", "SELECTED", "1"),
                listOf("ja", "ALL", "1"),
            ),
            rows(
                reopened,
                "SELECT language, scopeMode, dictionaryRevision FROM vocabulary_language_state " +
                    "ORDER BY language",
            ),
        )
        assertEquals(
            listOf(
                listOf("lex-en-1", "FORCE"),
                listOf("lex-ja-1", "IGNORE"),
            ),
            rows(
                reopened,
                "SELECT l.externalUuid, p.preference FROM lexeme_study_preferences p " +
                    "JOIN lexemes l ON l.id = p.lexemeId ORDER BY l.externalUuid",
            ),
        )

        // The restored dictionary can be updated and removed without the source file.
        val repository = RoomVocabularyDictionaryImportRepository(reopened)
        val plan = repository.plan(
            listOf(
                VocabularyValidRow(
                    sourceRowNumber = 1,
                    language = SupportedLanguage.ENGLISH,
                    displayForm = "linger",
                    normalizedForm = "linger",
                    meaning = "新释义",
                    partOfSpeech = "verb",
                ),
            ),
        )
        val applied = repository.apply(plan) as? com.lyricautopsy.app.vocabulary.VocabularyDictionaryApplyOutcome.Applied
            ?: throw AssertionError("dictionary update failed: ${repository.apply(plan)}")
        assertTrue(applied.summary.languages.isNotEmpty())
        assertEquals(
            listOf(listOf("2")),
            rows(
                reopened,
                "SELECT dictionaryRevision FROM vocabulary_language_state WHERE language = 'en'",
            ),
        )
        assertEquals(
            listOf(listOf("新释义")),
            rows(
                reopened,
                "SELECT meaning FROM vocabulary_senses WHERE language = 'en' " +
                    "AND normalizedForm = 'linger' ORDER BY senseOrder LIMIT 1",
            ),
        )
        val removed = repository.remove("ja")
            as? com.lyricautopsy.app.vocabulary.VocabularyDictionaryRemoveOutcome.Removed
            ?: throw AssertionError("dictionary removal failed")
        assertEquals(1, removed.removedEntries)
        assertEquals(0, scalar(reopened, "SELECT COUNT(*) FROM vocabulary_entries WHERE language = 'ja'"))
        assertEquals(0, scalar(reopened, "SELECT COUNT(*) FROM vocabulary_senses WHERE language = 'ja'"))
        assertEquals(2L, scalar(reopened, "SELECT dictionaryRevision FROM vocabulary_language_state WHERE language = 'ja'"))
        // Removal keeps lexemes, groups, memberships, preferences and notes.
        assertEquals(3L, scalar(reopened, "SELECT COUNT(*) FROM lexemes"))
        assertEquals(4L, scalar(reopened, "SELECT COUNT(*) FROM vocabulary_memberships"))
        assertEquals(2L, scalar(reopened, "SELECT COUNT(*) FROM lexeme_study_preferences"))
        assertEquals(1L, scalar(reopened, "SELECT COUNT(*) FROM user_lexeme_content"))
        assertTrue(enLexemeId > 0L)
    }

    @Test
    fun reducedV3PackageRestoresPersonalDataWithoutClearingLocalDictionary() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "v3-reduced-source-$suffix.db"
        val targetName = "v3-reduced-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        seedSource(source)
        val reducedBytes = assemble(source, includeDictionaries = false).packageText
            .toByteArray(Charsets.UTF_8)
        source.close()

        val target = openDatabase(targetName)
        // Populate a local dictionary and preference unrelated to the reduced package.
        val localLexemeId = target.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "lex-local-only",
                language = "en",
                normalizedForm = "localword",
                displayForm = "localword",
                partOfSpeech = "noun",
                ipa = null,
                reading = null,
                baseMeaning = "本地词",
                meaningSource = "DICTIONARY",
                createdAt = 1L,
            ),
        )
        target.studyScopeDao().ensureLanguageState("en")
        target.studyScopeDao().upsertPreference(localLexemeId, StudyPreference.FORCE.storageKey)
        target.vocabularyDictionaryDao().insertEntry(
            VocabularyEntryEntity(
                language = "en",
                normalizedForm = "localword",
                displayForm = "localword",
                searchKey = vocabularySearchKey("en", "localword"),
            ),
        )
        target.vocabularyDictionaryDao().insertSenses(
            listOf(VocabularySenseEntity("en", "localword", 0, "noun", "本地词", null, null)),
        )
        target.vocabularyDictionaryDao().ensureLanguageState("en")
        target.vocabularyDictionaryDao().bumpDictionaryRevision("en")
        target.vocabularyMembershipDao().insertGroupIfAbsent("en", "localgroup", "本地分组")
        target.vocabularyMembershipDao().insertMemberships(
            listOf(com.lyricautopsy.app.data.VocabularyMembershipEntity("en", "localgroup", "localword")),
        )

        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val ready = service.preview { ByteArrayInputStream(reducedBytes) } as? MigrationImportRead.Ready
            ?: throw AssertionError("reduced v3 package rejected")
        assertEquals(0, ready.preview.summary.vocabularyEntries)
        assertFalse(ready.preview.isBlocked)

        service.confirm(
            MigrationImportPrepared(ready) { ByteArrayInputStream(reducedBytes) },
            MigrationImportMode.REPLACE,
        )

        // Omitted dictionary: local entry and its revision stay untouched.
        assertEquals(
            listOf(listOf("localword", "localword")),
            rows(
                target,
                "SELECT normalizedForm, displayForm FROM vocabulary_entries WHERE language = 'en'",
            ),
        )
        assertEquals(
            listOf(listOf("本地词")),
            rows(target, "SELECT meaning FROM vocabulary_senses WHERE language = 'en'"),
        )
        assertEquals(1L, scalar(target, "SELECT dictionaryRevision FROM vocabulary_language_state WHERE language = 'en'"))
        // Represented groups, scope and preferences were adopted by REPLACE.
        assertEquals(
            listOf(listOf("cet4", "CET-4", "0"), listOf("ielts", "IELTS", "1")),
            rows(
                target,
                "SELECT groupKey, displayName, selected FROM vocabulary_groups " +
                    "WHERE language = 'en' ORDER BY groupKey",
            ),
        )
        assertEquals(
            listOf(listOf("SELECTED")),
            rows(target, "SELECT scopeMode FROM vocabulary_language_state WHERE language = 'en'"),
        )
        assertEquals(
            listOf(
                listOf("lex-en-1", "FORCE"),
                listOf("lex-local-only", "FORCE"),
            ),
            rows(
                target,
                "SELECT l.externalUuid, p.preference FROM lexeme_study_preferences p " +
                    "JOIN lexemes l ON l.id = p.lexemeId WHERE l.language = 'en' ORDER BY l.externalUuid",
            ),
        )
        // Unrelated local preference is preserved because it is not represented.
        assertEquals(
            listOf(listOf("FORCE")),
            rows(
                target,
                "SELECT p.preference FROM lexeme_study_preferences p WHERE p.lexemeId = ?",
                localLexemeId.toString(),
            ),
        )
        assertEquals(0L, scalar(target, "SELECT COUNT(*) FROM vocabulary_entries WHERE language = 'ja'"))
    }

    @Test
    fun legacyV2PackageNeverErasesLocalVocabulary() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "v3-legacy-source-$suffix.db"
        val targetName = "v3-legacy-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        seedSource(source)
        val legacyBytes = asLegacyV2(assemble(source, includeDictionaries = true)).packageText
            .toByteArray(Charsets.UTF_8)
        source.close()

        val target = openDatabase(targetName)
        val lexemeId = target.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "legacy-local-lexeme",
                language = "en",
                normalizedForm = "keep",
                displayForm = "keep",
                partOfSpeech = null,
                ipa = null,
                reading = null,
                baseMeaning = "保留",
                meaningSource = null,
                createdAt = 1L,
            ),
        )
        target.studyScopeDao().ensureLanguageState("en")
        target.studyScopeDao().updateScopeMode("en", ScopeMode.SELECTED.storageKey)
        target.studyScopeDao().insertGroupIfAbsent("en", "keepgroup", "保留分组")
        target.studyScopeDao().selectGroups("en", listOf("keepgroup"))
        target.vocabularyMembershipDao().insertMemberships(
            listOf(com.lyricautopsy.app.data.VocabularyMembershipEntity("en", "keepgroup", "keep")),
        )
        target.vocabularyDictionaryDao().insertEntry(
            VocabularyEntryEntity(
                "en", "keep", "keep", vocabularySearchKey("en", "keep"),
            ),
        )
        target.studyScopeDao().upsertPreference(lexemeId, StudyPreference.IGNORE.storageKey)
        val vocabularyBefore = vocabularySnapshot(target)

        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val ready = service.preview { ByteArrayInputStream(legacyBytes) } as? MigrationImportRead.Ready
            ?: throw AssertionError("legacy v2 package rejected")
        assertEquals(MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION, ready.preview.schemaVersion)
        for (mode in MigrationImportMode.entries) {
            val current = service.preview { ByteArrayInputStream(legacyBytes) }
                as? MigrationImportRead.Ready
                ?: throw AssertionError("legacy v2 package rejected for $mode")
            service.confirm(
                MigrationImportPrepared(current) { ByteArrayInputStream(legacyBytes) },
                mode,
            )
            assertEquals(vocabularyBefore, vocabularySnapshot(target))
        }
    }

    @Test
    fun mergePreservesLocalConflictsKeepsScopeAndUnionsMembershipsIdempotently() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "v3-merge-source-$suffix.db"
        val targetName = "v3-merge-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        seedSource(source)
        val fullBytes = assemble(source, includeDictionaries = true).packageText
            .toByteArray(Charsets.UTF_8)
        source.close()

        val target = openDatabase(targetName)
        target.studyScopeDao().ensureLanguageState("en")
        target.studyScopeDao().updateScopeMode("en", ScopeMode.SELECTED.storageKey)
        target.studyScopeDao().insertGroupIfAbsent("en", "localgroup", "本地分组")
        target.studyScopeDao().selectGroups("en", listOf("localgroup"))
        target.vocabularyMembershipDao().insertMemberships(
            listOf(com.lyricautopsy.app.data.VocabularyMembershipEntity("en", "localgroup", "localword")),
        )
        target.vocabularyDictionaryDao().insertEntry(
            VocabularyEntryEntity("en", "linger", "linger", vocabularySearchKey("en", "linger")),
        )
        target.vocabularyDictionaryDao().insertSenses(
            listOf(VocabularySenseEntity("en", "linger", 0, "verb", "本地保留释义", null, null)),
        )
        target.vocabularyDictionaryDao().ensureLanguageState("en")
        target.vocabularyDictionaryDao().bumpDictionaryRevision("en")
        val localLexemeId = target.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "lex-en-1",
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                partOfSpeech = "verb",
                ipa = "/ˈlɪŋɡər/",
                reading = null,
                baseMeaning = "停留",
                meaningSource = "DICTIONARY",
                createdAt = 1L,
            ),
        )
        target.studyScopeDao().upsertPreference(localLexemeId, StudyPreference.IGNORE.storageKey)

        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val ready = service.preview { ByteArrayInputStream(fullBytes) } as? MigrationImportRead.Ready
            ?: throw AssertionError("v3 package rejected for merge")
        assertFalse(ready.preview.isBlocked)
        service.confirm(
            MigrationImportPrepared(ready) { ByteArrayInputStream(fullBytes) },
            MigrationImportMode.MERGE,
        )

        // Local selected set stays localgroup; incoming groups are added unselected
        // and memberships are unioned, never broadening the current scope.
        assertEquals(
            listOf(listOf("en", "SELECTED")),
            rows(
                target,
                "SELECT language, scopeMode FROM vocabulary_language_state WHERE language = 'en'",
            ),
        )
        assertEquals(
            listOf(
                listOf("cet4", "CET-4", "0"),
                listOf("ielts", "IELTS", "0"),
                listOf("localgroup", "本地分组", "1"),
            ),
            rows(
                target,
                "SELECT groupKey, displayName, selected FROM vocabulary_groups " +
                    "WHERE language = 'en' ORDER BY groupKey",
            ),
        )
        assertEquals(
            listOf(
                listOf("cet4", "happy"),
                listOf("ielts", "happy"),
                listOf("ielts", "linger"),
                listOf("localgroup", "localword"),
            ),
            rows(
                target,
                "SELECT groupKey, normalizedForm FROM vocabulary_memberships " +
                    "WHERE language = 'en' ORDER BY groupKey, normalizedForm",
            ),
        )
        // Local dictionary conflict is kept; missing incoming head is added and
        // the language revision bumps exactly once for that change.
        assertEquals(
            listOf(
                listOf("happy", "0"),
                listOf("linger", "1"),
            ),
            rows(
                target,
                "SELECT e.normalizedForm, " +
                    "(SELECT COUNT(*) FROM vocabulary_senses s WHERE s.language = e.language " +
                    "AND s.normalizedForm = e.normalizedForm) FROM vocabulary_entries e " +
                    "WHERE e.language = 'en' ORDER BY e.normalizedForm",
            ),
        )
        assertEquals(
            listOf(listOf("本地保留释义")),
            rows(
                target,
                "SELECT meaning FROM vocabulary_senses WHERE language = 'en' " +
                    "AND normalizedForm = 'linger' ORDER BY senseOrder LIMIT 1",
            ),
        )
        assertEquals(2L, scalar(target, "SELECT dictionaryRevision FROM vocabulary_language_state WHERE language = 'en'"))
        // Local preference wins over incoming FORCE; missing ja preference is filled.
        assertEquals(
            listOf(
                listOf("lex-en-1", "IGNORE"),
                listOf("lex-ja-1", "IGNORE"),
            ),
            rows(
                target,
                "SELECT l.externalUuid, p.preference FROM lexeme_study_preferences p " +
                    "JOIN lexemes l ON l.id = p.lexemeId ORDER BY l.externalUuid",
            ),
        )

        // Repeating the same merge preview/confirm is a no-op and does not bump revisions.
        val beforeRepeat = semanticVocabulary(target)
        val repeatReady = service.preview { ByteArrayInputStream(fullBytes) } as? MigrationImportRead.Ready
            ?: throw AssertionError("repeat v3 preview rejected")
        service.confirm(
            MigrationImportPrepared(repeatReady) { ByteArrayInputStream(fullBytes) },
            MigrationImportMode.MERGE,
        )
        assertEquals(beforeRepeat, semanticVocabulary(target))
        assertEquals(2L, scalar(target, "SELECT dictionaryRevision FROM vocabulary_language_state WHERE language = 'en'"))
    }

    @Test
    fun replaceAdoptsSnapshotResetsFollowAndReplacesOnlyIncludedDictionaries() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "v3-replace-source-$suffix.db"
        val targetName = "v3-replace-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        seedSource(source)
        val fullBytes = assemble(source, includeDictionaries = true).packageText
            .toByteArray(Charsets.UTF_8)
        source.close()

        val target = openDatabase(targetName)
        target.studyScopeDao().ensureLanguageState("en")
        target.studyScopeDao().updateScopeMode("en", ScopeMode.ALL.storageKey)
        target.studyScopeDao().insertGroupIfAbsent("en", "old", "旧分组")
        target.studyScopeDao().selectGroups("en", listOf("old"))
        target.vocabularyMembershipDao().insertMemberships(
            listOf(com.lyricautopsy.app.data.VocabularyMembershipEntity("en", "old", "oldword")),
        )
        target.vocabularyDictionaryDao().insertEntry(
            VocabularyEntryEntity("en", "oldword", "oldword", "oldword"),
        )
        val harborId = target.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "lex-harbor-1",
                language = "en",
                normalizedForm = "harbor",
                displayForm = "harbor",
                partOfSpeech = "noun",
                ipa = null,
                reading = null,
                baseMeaning = "港口",
                meaningSource = "DICTIONARY",
                createdAt = 1L,
            ),
        )
        target.studyScopeDao().upsertPreference(harborId, StudyPreference.FORCE.storageKey)
        val localOnlyId = target.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "lex-local-only",
                language = "en",
                normalizedForm = "localonly",
                displayForm = "localonly",
                partOfSpeech = null,
                ipa = null,
                reading = null,
                baseMeaning = "本地",
                meaningSource = null,
                createdAt = 2L,
            ),
        )
        target.studyScopeDao().upsertPreference(localOnlyId, StudyPreference.IGNORE.storageKey)

        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val ready = service.preview { ByteArrayInputStream(fullBytes) } as? MigrationImportRead.Ready
            ?: throw AssertionError("v3 package rejected for replace")
        service.confirm(
            MigrationImportPrepared(ready) { ByteArrayInputStream(fullBytes) },
            MigrationImportMode.REPLACE,
        )

        assertEquals(
            listOf(
                listOf("en", "cet4", "CET-4", "0"),
                listOf("en", "ielts", "IELTS", "1"),
                listOf("ja", "n5", "N5", "1"),
            ),
            rows(
                target,
                "SELECT language, groupKey, displayName, selected FROM vocabulary_groups " +
                    "ORDER BY language, groupKey",
            ),
        )
        assertEquals(
            listOf(
                listOf("en", "cet4", "happy"),
                listOf("en", "ielts", "happy"),
                listOf("en", "ielts", "linger"),
                listOf("ja", "n5", "残る"),
            ),
            rows(
                target,
                "SELECT language, groupKey, normalizedForm FROM vocabulary_memberships " +
                    "ORDER BY language, groupKey, normalizedForm",
            ),
        )
        assertEquals(
            listOf(listOf("en", "SELECTED"), listOf("ja", "ALL")),
            rows(
                target,
                "SELECT language, scopeMode FROM vocabulary_language_state ORDER BY language",
            ),
        )
        // Included dictionaries are replaced: local-only head removed, senses replaced.
        assertEquals(
            listOf("en/happy", "en/linger", "ja/残る"),
            rows(
                target,
                "SELECT language || '/' || normalizedForm FROM vocabulary_entries " +
                    "ORDER BY language, normalizedForm",
            ).map { it.single().orEmpty() },
        )
        assertEquals(
            listOf(listOf("停留"), listOf("逗留")),
            rows(
                target,
                "SELECT meaning FROM vocabulary_senses WHERE language = 'en' " +
                    "AND normalizedForm = 'linger' ORDER BY senseOrder",
            ),
        )
        // Represented FOLLOW resets the local FORCE exception; unrepresented local
        // preference is preserved.
        assertEquals(
            listOf(
                listOf("lex-en-1", "FORCE"),
                listOf("lex-ja-1", "IGNORE"),
                listOf("lex-local-only", "IGNORE"),
            ),
            rows(
                target,
                "SELECT l.externalUuid, p.preference FROM lexeme_study_preferences p " +
                    "JOIN lexemes l ON l.id = p.lexemeId ORDER BY l.externalUuid",
            ),
        )
        assertEquals(
            listOf(listOf("FOLLOW")),
            rows(
                target,
                "SELECT COALESCE((SELECT p.preference FROM lexeme_study_preferences p " +
                    "JOIN lexemes l ON l.id = p.lexemeId WHERE l.externalUuid = 'lex-harbor-1'), 'FOLLOW')",
            ),
        )
    }

    @Test
    fun invalidV3ContentAndLocalIdentityConflictsBlockBeforeAnyWrite() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "v3-invalid-source-$suffix.db"
        val targetName = "v3-invalid-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        seedSource(source)
        val packageBytes = assemble(source, includeDictionaries = true).packageText
            .toByteArray(Charsets.UTF_8)
        source.close()

        val target = openDatabase(targetName)
        // Same UUID as the package lexeme but a different (language, form).
        target.migrationImportDao().insertLexeme(
            LexemeEntity(
                externalUuid = "lex-en-1",
                language = "ja",
                normalizedForm = "違う",
                displayForm = "違う",
                partOfSpeech = null,
                ipa = null,
                reading = null,
                baseMeaning = "不同",
                meaningSource = null,
                createdAt = 1L,
            ),
        )
        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val identityReady = service.preview { ByteArrayInputStream(packageBytes) }
            as MigrationImportRead.Ready
        assertTrue(identityReady.preview.isBlocked)
        assertTrue(
            identityReady.preview.conflicts.any {
                it.kind == MigrationImportConflictKind.LEXEME_IDENTITY_CONFLICT && it.blocking
            },
        )
        val beforeIdentity = rowCounts(target)
        assertFailsWithMessage("冲突") {
            service.confirm(
                MigrationImportPrepared(identityReady) { ByteArrayInputStream(packageBytes) },
                MigrationImportMode.MERGE,
            )
        }
        assertEquals(beforeIdentity, rowCounts(target))

        // Same K with a different UUID stays an independent peer. The preview
        // reports the competing default and MERGE retains the local choice.
        val secondName = "v3-head-target-$suffix.db"
        trackDatabases(secondName)
        val second = openDatabase(secondName)
        second.migrationImportDao().insertLexeme(
            LexemeEntity(
                externalUuid = "other-local-uuid",
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                partOfSpeech = null,
                ipa = null,
                reading = null,
                baseMeaning = "本地",
                meaningSource = null,
                createdAt = 1L,
            ),
        )
        val secondService = DefaultMigrationImportService(
            second.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val headReady = secondService.preview { ByteArrayInputStream(packageBytes) }
            as MigrationImportRead.Ready
        assertFalse(headReady.preview.isBlocked)
        val defaultConflict = headReady.preview.conflicts.single {
            it.kind == MigrationImportConflictKind.RECOGNITION_DEFAULT_CONFLICT
        }
        assertFalse(defaultConflict.blocking)
        assertEquals("lex-en-1", defaultConflict.identity)
        assertTrue(defaultConflict.detail.contains("other-local-uuid"))
        val mergedHead = secondService.confirm(
            MigrationImportPrepared(headReady) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.MERGE,
        )
        assertEquals(3, mergedHead.insertedLexemes)
        assertEquals(
            listOf(listOf("lex-en-1"), listOf("other-local-uuid")),
            rows(
                second,
                "SELECT externalUuid FROM lexemes WHERE language = 'en' " +
                    "AND normalizedForm = 'linger' ORDER BY externalUuid",
            ),
        )
        assertEquals(
            listOf(listOf("other-local-uuid")),
            rows(
                second,
                "SELECT externalUuid FROM lexemes WHERE language = 'en' " +
                    "AND normalizedForm = 'linger' AND recognitionDefault = 1",
            ),
        )
        assertEquals(
            listOf(listOf("lex-en-1")),
            rows(
                second,
                "SELECT externalUuid FROM lexemes WHERE externalUuid = 'lex-en-1' " +
                    "AND recognitionDefault IS NULL",
            ),
        )

        // A hand-built snapshot with an orphan preference is refused inside the transaction.
        val verified = MigrationPackageVerifier.verify { ByteArrayInputStream(packageBytes) }
            as MigrationPackageVerification.Verified
        val validSnapshot = (MigrationImportReader.read(
            verified,
            MigrationImportLibrarySnapshot(),
        ) as MigrationImportRead.Ready).snapshot
        val orphan = validSnapshot.copy(
            studyPreferences = validSnapshot.studyPreferences +
                ExportedStudyPreference("ghost-lexeme", StudyPreference.FORCE.storageKey),
        )
        val beforeOrphan = rowCounts(second)
        assertFailsWithMessage("词汇与学习设置无效") {
            second.migrationImportDao().applyImport(
                orphan,
                MigrationImportMode.REPLACE,
                emptyMap(),
                emptyMap(),
            )
        }
        assertEquals(beforeOrphan, rowCounts(second))
    }

    @Test
    fun staleV3PreviewAndInjectedFailureRollBackAndCancellationWritesNothing() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "v3-stale-source-$suffix.db"
        val targetName = "v3-stale-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        seedSource(source)
        val packageBytes = assemble(source, includeDictionaries = true).packageText
            .toByteArray(Charsets.UTF_8)
        source.close()

        val target = openDatabase(targetName)
        target.studyScopeDao().ensureLanguageState("en")
        target.studyScopeDao().updateScopeMode("en", ScopeMode.ALL.storageKey)
        target.studyScopeDao().insertGroupIfAbsent("en", "old", "旧分组")
        target.vocabularyDictionaryDao().insertEntry(
            VocabularyEntryEntity("en", "oldword", "oldword", "oldword"),
        )
        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val ready = service.preview { ByteArrayInputStream(packageBytes) } as? MigrationImportRead.Ready
            ?: throw AssertionError("v3 package rejected")
        // Change local vocabulary after preview: the old preview is stale.
        target.studyScopeDao().updateScopeMode("en", ScopeMode.SELECTED.storageKey)
        val beforeStale = rowCounts(target)
        assertFailsWithMessage("预览后已发生变化") {
            service.confirm(
                MigrationImportPrepared(ready) { ByteArrayInputStream(packageBytes) },
                MigrationImportMode.REPLACE,
            )
        }
        assertEquals(beforeStale, rowCounts(target))

        // A fresh preview succeeds, then an injected late failure rolls everything back.
        val fresh = service.preview { ByteArrayInputStream(packageBytes) } as? MigrationImportRead.Ready
            ?: throw AssertionError("fresh v3 preview rejected")
        target.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_v3_restore BEFORE INSERT ON vocabulary_memberships " +
                "BEGIN SELECT RAISE(ABORT, 'injected vocabulary failure'); END",
        )
        val beforeFailure = rowCounts(target)
        val beforeSemantic = semanticVocabulary(target)
        val injectedFailure = try {
            service.confirm(
                MigrationImportPrepared(fresh) { ByteArrayInputStream(packageBytes) },
                MigrationImportMode.REPLACE,
            )
            null
        } catch (caught: Throwable) {
            caught
        }
        assertTrue("expected injected failure, got $injectedFailure", injectedFailure != null)
        assertEquals(beforeFailure, rowCounts(target))
        assertEquals(beforeSemantic, semanticVocabulary(target))
        target.close()

        val reopened = openDatabase(targetName)
        assertEquals(beforeFailure, rowCounts(reopened))
        reopened.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_v3_restore")
        val retryService = DefaultMigrationImportService(
            reopened.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val retryReady = retryService.preview { ByteArrayInputStream(packageBytes) }
            as? MigrationImportRead.Ready ?: throw AssertionError("retry preview rejected")
        retryService.confirm(
            MigrationImportPrepared(retryReady) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.REPLACE,
        )
        assertEquals(3L, scalar(reopened, "SELECT COUNT(*) FROM vocabulary_entries"))

        // Cancelling a prepared v3 preview never calls the write path.
        val cancelName = "v3-cancel-$suffix.db"
        trackDatabases(cancelName)
        val cancelDb = openDatabase(cancelName)
        val cancelService = DefaultMigrationImportService(
            cancelDb.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val controller = MigrationImportController(cancelService, scope)
            controller.prepare { ByteArrayInputStream(packageBytes) }
            withTimeout(5_000) {
                while (controller.state.value.phase != MigrationImportPhase.READY) delay(5)
            }
            controller.cancel()
            controller.confirm(MigrationImportMode.REPLACE)
            delay(50)
            assertEquals(MigrationImportPhase.CANCELLED, controller.state.value.phase)
            assertEquals(0L, scalar(cancelDb, "SELECT COUNT(*) FROM tracks"))
            assertEquals(0L, scalar(cancelDb, "SELECT COUNT(*) FROM vocabulary_entries"))
        } finally {
            scope.cancel()
        }
    }

    // -----------------------------------------------------------------
    // Seed / export / assertion helpers
    // -----------------------------------------------------------------

    private suspend fun seedSource(database: LyricAutopsyDatabase): Long {
        val trackId = database.trackDao().insertTrackRow(
            TrackEntity(
                externalUuid = SOURCE_SONG,
                title = "Source Song",
                artist = "Artist",
                durationMs = 180_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "fp-$SOURCE_SONG",
                createdAt = BASE_TIME,
            ),
        )
        database.trackDao().insertLyricVersion(
            LyricVersionEntity(
                versionUuid = V1,
                trackId = trackId,
                displayName = "旧版",
                fileName = "v1.lrc",
                primaryLanguage = "en",
                isMixedLanguage = false,
                splitRule = "CUSTOM",
                separator = null,
                contentFingerprint = "fp-v1",
                createdAt = BASE_TIME + 100L,
            ),
        )
        database.trackDao().insertLyricVersion(
            LyricVersionEntity(
                versionUuid = V2,
                trackId = trackId,
                displayName = "新版",
                fileName = "v2.lrc",
                primaryLanguage = "en",
                isMixedLanguage = false,
                splitRule = "CUSTOM",
                separator = null,
                contentFingerprint = "fp-v2",
                createdAt = BASE_TIME + 200L,
            ),
        )
        database.trackDao().insertTrackLyricState(
            TrackLyricStateEntity(
                trackId = trackId,
                activeVersionUuid = V2,
                showTranslations = true,
            ),
        )
        database.trackDao().insertLyricLinesForVersion(
            trackId,
            V1,
            listOf(sourceLine(trackId, V1, "old line")),
        )
        database.trackDao().insertLyricLinesForVersion(
            trackId,
            V2,
            listOf(sourceLine(trackId, V2, "Every memory seems to linger")),
        )
        val v2LineId = lineId(database, trackId, V2, LINE_1)

        val enLexemeId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "lex-en-1",
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                partOfSpeech = "verb",
                ipa = "/ˈlɪŋɡər/",
                reading = null,
                baseMeaning = "停留",
                meaningSource = "DICTIONARY",
                createdAt = BASE_TIME + 300L,
            ),
        )
        val jaLexemeId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "lex-ja-1",
                language = "ja",
                normalizedForm = "残る",
                displayForm = "残る",
                partOfSpeech = "verb",
                ipa = null,
                reading = "のこる",
                baseMeaning = "留下",
                meaningSource = "DICTIONARY",
                createdAt = BASE_TIME + 301L,
            ),
        )
        database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "lex-harbor-1",
                language = "en",
                normalizedForm = "harbor",
                displayForm = "harbor",
                partOfSpeech = "noun",
                ipa = null,
                reading = null,
                baseMeaning = "港口",
                meaningSource = "DICTIONARY",
                createdAt = BASE_TIME + 302L,
            ),
        )
        val occurrenceIds = database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = enLexemeId,
                    lyricLineId = v2LineId,
                    language = "en",
                    surface = "linger",
                    utf16Start = 22,
                    utf16End = 28,
                    contextualMeaning = "源上下文",
                    provenance = "DICTIONARY",
                    createdAt = BASE_TIME + 320L,
                ),
            ),
        )
        database.reviewStateDao().upsertState(
            ReviewStateEntity(
                lexemeId = enLexemeId,
                lastRating = "KNOW",
                lastReviewedAt = BASE_TIME + 500L,
                dueAt = BASE_TIME + 86_500_000L,
                reviewCount = 3,
                updatedAt = BASE_TIME + 500L,
            ),
        )
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO review_events (externalUuid, lexemeId, initialRating, finalRating, " +
                "wasRerated, detailOpened, occurredAt, responseTimeMs, schedulerVersion) " +
                "VALUES ('event-v3-1', ?, 'FUZZY', 'KNOW', 1, 1, ?, 900, 'v1')",
            arrayOf(enLexemeId, BASE_TIME + 500L),
        )
        database.userContentDao().upsertContent(
            UserLexemeContentEntity(
                lexemeId = enLexemeId,
                note = "源笔记",
                familiarity = Familiarity.LEARNING.storageKey,
                hidden = false,
                updatedAt = BASE_TIME + 600L,
            ),
        )
        database.userContentDao().upsertOverride(
            UserOverrideEntity(
                lexemeId = enLexemeId,
                field = "MEANING",
                value = "源释义",
                updatedAt = BASE_TIME + 600L,
            ),
        )
        database.userContentDao().upsertOverride(
            UserOverrideEntity(
                lexemeId = enLexemeId,
                field = "IPA",
                value = "/ˈlɪŋɡə/",
                updatedAt = BASE_TIME + 600L,
            ),
        )
        database.userContentDao().upsertOverride(
            UserOverrideEntity(
                lexemeId = jaLexemeId,
                field = "READING",
                value = "のこる",
                updatedAt = BASE_TIME + 610L,
            ),
        )
        database.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "clip-v3",
                trackId = trackId,
                sourceVersionUuid = V2,
                lyricLineId = v2LineId,
                lineKey = LINE_1,
                lineOrder = 1,
                contextText = "Every memory seems to linger",
                occurrenceId = occurrenceIds.single(),
                utf16Start = 2,
                utf16End = 10,
                selectedText = "memory",
                name = "源片段",
                startMs = 1_000L,
                endMs = 2_500L,
                source = "外部标注",
                estimated = true,
                createdAt = BASE_TIME + 800L,
            ),
        )

        val scope = database.studyScopeDao()
        scope.ensureLanguageState("en")
        scope.updateScopeMode("en", ScopeMode.SELECTED.storageKey)
        scope.ensureLanguageState("ja")
        scope.updateScopeMode("ja", ScopeMode.ALL.storageKey)
        scope.insertGroupIfAbsent("en", "ielts", "IELTS")
        scope.insertGroupIfAbsent("en", "cet4", "CET-4")
        scope.insertGroupIfAbsent("ja", "n5", "N5")
        scope.selectGroups("en", listOf("ielts"))
        scope.selectGroups("ja", listOf("n5"))
        database.vocabularyMembershipDao().insertMemberships(
            listOf(
                com.lyricautopsy.app.data.VocabularyMembershipEntity("en", "cet4", "happy"),
                com.lyricautopsy.app.data.VocabularyMembershipEntity("en", "ielts", "happy"),
                com.lyricautopsy.app.data.VocabularyMembershipEntity("en", "ielts", "linger"),
                com.lyricautopsy.app.data.VocabularyMembershipEntity("ja", "n5", "残る"),
            ),
        )
        val dictionary = database.vocabularyDictionaryDao()
        dictionary.insertEntry(
            VocabularyEntryEntity("en", "linger", "linger", vocabularySearchKey("en", "linger")),
        )
        dictionary.insertSenses(
            listOf(
                VocabularySenseEntity("en", "linger", 0, "verb", "停留", "/ˈlɪŋɡər/", null),
                VocabularySenseEntity("en", "linger", 1, "noun", "逗留", null, null),
            ),
        )
        dictionary.insertEntry(
            VocabularyEntryEntity("en", "happy", "happy", vocabularySearchKey("en", "happy")),
        )
        dictionary.insertEntry(
            VocabularyEntryEntity("ja", "残る", "残る", vocabularySearchKey("ja", "残る")),
        )
        dictionary.insertSenses(
            listOf(VocabularySenseEntity("ja", "残る", 0, "verb", "留下", null, "のこる")),
        )
        scope.upsertPreference(enLexemeId, StudyPreference.FORCE.storageKey)
        scope.upsertPreference(jaLexemeId, StudyPreference.IGNORE.storageKey)
        return enLexemeId
    }

    private fun sourceLine(
        trackId: Long,
        versionUuid: String,
        text: String,
    ): LyricLineEntity = LyricLineEntity(
        trackId = trackId,
        versionUuid = versionUuid,
        lineOrder = 1,
        rawStartTimeMs = 1_000L,
        rawEndTimeMs = 4_000L,
        rawLineNumber = 1,
        rawText = text,
        startTimeMs = 1_200L,
        endTimeMs = 4_000L,
        timingSource = "DERIVED",
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = "VALID",
        lineKey = LINE_1,
        translationText = null,
        translationRow = null,
        inlineRangesJson = null,
    )

    private suspend fun assemble(
        database: LyricAutopsyDatabase,
        includeDictionaries: Boolean,
    ): MigrationPackageAssembly {
        val packager = MigrationAudioPackager(
            source = RoomMigrationAudioExportSource(database.migrationAudioExportDao()),
            reader = object : MigrationAudioReader {
                override fun displayName(locator: String): String? = null
                override fun byteSize(locator: String): Long? = null
                override fun open(locator: String): java.io.InputStream? = null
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
            appIdentity = MigrationAppIdentity("1.13.0-v3-device", 1_130L),
            now = { BASE_TIME + 9_000L },
            practiceClips = RoomMigrationPracticeClipExportSource(
                database.migrationPracticeClipExportDao(),
            ),
            vocabulary = RoomMigrationVocabularyExportSource(
                database.migrationVocabularyExportDao(),
            ),
        ).assemble(MigrationMediaPolicy.METADATA_ONLY, includeDictionaries)
        return (result as? MigrationPackageAssemblyResult.Ready
            ?: throw AssertionError("device v3 export rejected: $result")).assembly
    }

    private fun asLegacyV2(assembly: MigrationPackageAssembly): MigrationPackageAssembly {
        val sections = LinkedHashMap<String, String>()
        MigrationSections.ALL_V2.forEach { section ->
            sections[section] = assembly.packageValue.sections.getValue(section)
        }
        val summary = MigrationDataSummary.fromSections(
            sections,
            MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION,
        ) ?: throw AssertionError("v2 sections are not arrays")
        val packageValue = MigrationPackage(
            manifest = assembly.packageValue.manifest.copy(
                schemaVersion = MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION,
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary,
            ),
            sections = sections,
        )
        val text = (MigrationManifestCodec.encode(packageValue) as MigrationPackageEncode.Valid).text
        return MigrationPackageAssembly(text, packageValue, assembly.audio)
    }

    private suspend fun assertFailsWithMessage(
        expected: String,
        block: suspend () -> Unit,
    ) {
        val failure = try {
            block()
            null
        } catch (caught: Throwable) {
            caught
        }
        assertTrue("expected failure containing '$expected', got $failure", failure != null)
        assertTrue(
            "expected failure containing '$expected', got ${failure?.message}",
            failure?.message.orEmpty().contains(expected),
        )
    }

    private suspend fun vocabularySnapshot(
        database: LyricAutopsyDatabase,
    ): Map<String, List<List<String?>>> {
        val db = database.openHelper.readableDatabase
        fun q(sql: String): List<List<String?>> = queryRows(db, sql)
        return linkedMapOf(
            "states" to q(
                "SELECT language, scopeMode, dictionaryRevision FROM vocabulary_language_state " +
                    "ORDER BY language",
            ),
            "groups" to q(
                "SELECT language, groupKey, displayName, selected FROM vocabulary_groups " +
                    "ORDER BY language, groupKey",
            ),
            "memberships" to q(
                "SELECT language, groupKey, normalizedForm FROM vocabulary_memberships " +
                    "ORDER BY language, groupKey, normalizedForm",
            ),
            "entries" to q(
                "SELECT language, normalizedForm, displayForm, searchKey FROM vocabulary_entries " +
                    "ORDER BY language, normalizedForm",
            ),
            "senses" to q(
                "SELECT language, normalizedForm, senseOrder, partOfSpeech, meaning, ipa, reading " +
                    "FROM vocabulary_senses ORDER BY language, normalizedForm, senseOrder",
            ),
            "preferences" to q(
                "SELECT l.externalUuid, p.preference FROM lexeme_study_preferences p " +
                    "JOIN lexemes l ON l.id = p.lexemeId ORDER BY l.externalUuid",
            ),
        )
    }

    private suspend fun semanticVocabulary(
        database: LyricAutopsyDatabase,
    ): Map<String, List<List<String?>>> = vocabularySnapshot(database)

    private suspend fun lineId(
        database: LyricAutopsyDatabase,
        trackId: Long,
        versionUuid: String,
        lineKey: String,
    ): Long = database.openHelper.readableDatabase.query(
        "SELECT id FROM lyric_lines WHERE trackId = ? AND versionUuid = ? AND lineKey = ? LIMIT 1",
        arrayOf(trackId.toString(), versionUuid, lineKey),
    ).use { cursor ->
        assertTrue(cursor.moveToFirst())
        cursor.getLong(0)
    }

    private fun rowCounts(database: LyricAutopsyDatabase): Map<String, Long> {
        val db = database.openHelper.readableDatabase
        return listOf(
            "tracks", "media_sources", "lyric_lines", "lyric_versions", "lexemes",
            "occurrences", "review_states", "review_events", "user_lexeme_content",
            "tags", "lexeme_tags", "user_overrides", "grammar_packs",
            "hidden_grammar_points", "practice_clips", "language_packs",
            "vocabulary_entries", "vocabulary_senses", "vocabulary_groups",
            "vocabulary_memberships", "vocabulary_language_state",
            "lexeme_study_preferences",
        ).associateWith { table -> scalar(database, "SELECT COUNT(*) FROM $table") }
    }

    private fun scalar(database: LyricAutopsyDatabase, sql: String): Long =
        database.openHelper.readableDatabase.query(sql, arrayOf<String>()).use { cursor ->
            cursor.moveToFirst()
            cursor.getLong(0)
        }

    private fun rows(
        database: LyricAutopsyDatabase,
        sql: String,
        vararg args: String,
    ): List<List<String?>> = queryRows(database.openHelper.readableDatabase, sql, *args)

    private fun queryRows(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        sql: String,
        vararg args: String,
    ): List<List<String?>> {
        val result = mutableListOf<List<String?>>()
        db.query(sql, args).use { cursor ->
            while (cursor.moveToNext()) {
                result += (0 until cursor.columnCount).map { index ->
                    if (cursor.isNull(index)) null else cursor.getString(index)
                }
            }
        }
        return result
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

    private companion object {
        const val SOURCE_SONG = "v3-source-song"
        const val V1 = "v3-version-1"
        const val V2 = "v3-version-2"
        const val LINE_1 = "en|Every memory seems to linger|1"
        const val BASE_TIME = 1_700_000_000_000L
    }
}
