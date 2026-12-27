package com.lyricautopsy.app.migration

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.UserOverrideEntity
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularyMembershipEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.study.ScopeMode
import com.lyricautopsy.app.study.StudyPreference
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.InputStream

/**
 * Ticket 21/22 device seam: the production Room vocabulary export source feeds
 * a real v3 package that the verifier and package reader accept, and the v3
 * restore path applies it idempotently.
 */
@RunWith(AndroidJUnit4::class)
class MigrationV3VocabularyDeviceTest {
    private lateinit var database: LyricAutopsyDatabase

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun roomSnapshotExportsPortableV3SectionsAndBlocksV3Restore() = runBlocking {
        val enLexemeId = seedLibrary()

        val assembly = assemble(includeDictionaries = true)
        val packageValue = assembly.packageValue
        assertEquals(MIGRATION_PACKAGE_SCHEMA_VERSION, packageValue.manifest.schemaVersion)
        assertEquals(MigrationSections.ALL_V4, packageValue.sections.keys.toList())
        MigrationSections.OPTIONAL_V4.forEach { section ->
            assertEquals("[]", packageValue.sections.getValue(section))
        }
        val summary = packageValue.manifest.dataSummary
        assertEquals(2, summary.vocabularySettings)
        assertEquals(3, summary.vocabularyGroups)
        assertEquals(4, summary.vocabularyMemberships)
        assertEquals(3, summary.vocabularyEntries)
        assertEquals(3, summary.studyPreferences)
        assertEquals(3, summary.lexemes)
        assertEquals(2, summary.userContent)
        assertFalse(assembly.packageText.contains("\"dictionaryRevision\""))
        assertFalse(assembly.packageText.contains("\"searchKey\""))
        assertFalse(assembly.packageText.contains("\"lexemeId\""))

        val verified = MigrationPackageVerifier.verify(assembly.packageText)
            as? MigrationPackageVerification.Verified
            ?: throw AssertionError("v3 package did not verify")
        assertEquals(MigrationSections.ALL_V4, verified.sections.map { it.name })

        val settings = MigrationVocabularyExport.decodeSettings(
            packageValue.sections.getValue(MigrationSections.VOCABULARY_SETTINGS),
        )
        assertEquals(
            listOf(
                ExportedVocabularySettings("en", ScopeMode.SELECTED.storageKey, true),
                ExportedVocabularySettings("ja", ScopeMode.ALL.storageKey, true),
            ),
            settings,
        )
        val groups = MigrationVocabularyExport.decodeGroups(
            packageValue.sections.getValue(MigrationSections.VOCABULARY_GROUPS),
        )
        assertEquals(
            listOf(
                ExportedVocabularyGroup("en", "cet4", "CET-4", false),
                ExportedVocabularyGroup("en", "ielts", "IELTS", true),
                ExportedVocabularyGroup("ja", "n5", "N5", false),
            ),
            groups,
        )
        val memberships = MigrationVocabularyExport.decodeMemberships(
            packageValue.sections.getValue(MigrationSections.VOCABULARY_MEMBERSHIPS),
        )
        assertEquals(
            listOf(
                ExportedVocabularyMembership("en", "cet4", "happy"),
                ExportedVocabularyMembership("en", "ielts", "happy"),
                ExportedVocabularyMembership("en", "ielts", "linger"),
                ExportedVocabularyMembership("ja", "n5", "残る"),
            ),
            memberships,
        )
        val entries = MigrationVocabularyExport.decodeEntries(
            packageValue.sections.getValue(MigrationSections.VOCABULARY_ENTRIES),
        )
        assertEquals(
            listOf("en/happy", "en/linger", "ja/残る"),
            entries.map { "${it.language}/${it.normalizedForm}" },
        )
        assertEquals(
            listOf(
                ExportedVocabularySense("verb", "停留", "/ˈlɪŋɡər/", null),
                ExportedVocabularySense("noun", "逗留", null, null),
            ),
            entries.single { it.normalizedForm == "linger" }.senses,
        )
        assertTrue(entries.single { it.normalizedForm == "happy" }.senses.isEmpty())
        val preferences = MigrationVocabularyExport.decodeStudyPreferences(
            packageValue.sections.getValue(MigrationSections.STUDY_PREFERENCES),
        )
        assertEquals(
            listOf(
                ExportedStudyPreference("lex-en-1", StudyPreference.FOLLOW.storageKey),
                ExportedStudyPreference("lex-en-2", StudyPreference.FORCE.storageKey),
                ExportedStudyPreference("lex-ja-1", StudyPreference.IGNORE.storageKey),
            ),
            preferences,
        )

        // Pronunciation-only corrections travel in the existing learner section.
        val userContent = MigrationUserContentExport.decodeUserContent(
            packageValue.sections.getValue(MigrationSections.USER_CONTENT),
        )
        val enContent = userContent.single { it.externalUuid == "lex-en-1" }
        assertEquals(
            listOf("IPA"),
            enContent.overrides.map { it.field },
        )
        assertEquals("/ˈlɪŋɡə/", enContent.overrides.single().value)
        val jaContent = userContent.single { it.externalUuid == "lex-ja-1" }
        assertEquals(listOf("READING"), jaContent.overrides.map { it.field })
        assertEquals("のこる", jaContent.overrides.single().value)

        // The reader accepts v3 for restore without the temporary block.
        val read = MigrationImportReader.read(verified, MigrationImportLibrarySnapshot())
        val ready = read as? MigrationImportRead.Ready
            ?: throw AssertionError("v3 preview was rejected: $read")
        assertEquals(settings, ready.snapshot.vocabularySettings)
        assertEquals(groups, ready.snapshot.vocabularyGroups)
        assertEquals(memberships, ready.snapshot.vocabularyMemberships)
        assertEquals(entries, ready.snapshot.vocabularyEntries)
        assertEquals(preferences, ready.snapshot.studyPreferences)
        assertFalse(ready.preview.isBlocked)
        assertTrue(
            ready.preview.conflicts.none {
                it.kind == MigrationImportConflictKind.RESTORE_VERSION_NOT_SUPPORTED
            },
        )

        // Re-applying the same package into its own source library is a no-op.
        val before = rowCounts()
        val result = database.migrationImportDao().applyImport(
            ready.snapshot,
            MigrationImportMode.MERGE,
            emptyMap(),
            emptyMap(),
        )
        assertEquals(0, result.insertedTracks)
        assertEquals(0, result.insertedLexemes)
        assertEquals(before, rowCounts())
        val overrides = database.userContentDao().overrides()
        assertEquals("/ˈlɪŋɡə/", overrides.single { it.field == "IPA" }.value)
        assertEquals("のこる", overrides.single { it.field == "READING" }.value)
        assertEquals(enLexemeId, overrides.single { it.field == "IPA" }.lexemeId)
    }

    @Test
    fun roomSnapshotCanDeliberatelyOmitDictionariesWhileKeepingPersonalData() = runBlocking {
        seedLibrary()
        val assembly = assemble(includeDictionaries = false)
        val packageValue = assembly.packageValue

        assertEquals(0, packageValue.manifest.dataSummary.vocabularyEntries)
        assertEquals("[]", packageValue.sections.getValue(MigrationSections.VOCABULARY_ENTRIES))
        val settings = MigrationVocabularyExport.decodeSettings(
            packageValue.sections.getValue(MigrationSections.VOCABULARY_SETTINGS),
        )
        assertTrue(settings.all { !it.dictionaryIncluded })
        assertEquals(3, packageValue.manifest.dataSummary.vocabularyGroups)
        assertEquals(4, packageValue.manifest.dataSummary.vocabularyMemberships)
        assertEquals(3, packageValue.manifest.dataSummary.studyPreferences)
        assertTrue(
            MigrationPackageVerifier.verify(assembly.packageText) is
                MigrationPackageVerification.Verified,
        )
    }

    private suspend fun seedLibrary(): Long {
        val enLinger = database.lexemeDao().insertLexeme(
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
        database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "lex-en-2",
                language = "en",
                normalizedForm = "harbor",
                displayForm = "harbor",
                partOfSpeech = "noun",
                ipa = null,
                reading = null,
                baseMeaning = "港口",
                meaningSource = "DICTIONARY",
                createdAt = 2L,
            ),
        )
        val jaNokoru = database.lexemeDao().insertLexeme(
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
                createdAt = 3L,
            ),
        )
        // Pronunciation-only corrections: no user_lexeme_content row exists.
        database.userContentDao().upsertOverride(
            UserOverrideEntity(
                lexemeId = enLinger,
                field = "IPA",
                value = "/ˈlɪŋɡə/",
                updatedAt = 10L,
            ),
        )
        database.userContentDao().upsertOverride(
            UserOverrideEntity(
                lexemeId = jaNokoru,
                field = "READING",
                value = "のこる",
                updatedAt = 11L,
            ),
        )
        database.studyScopeDao().ensureLanguageState("en")
        database.studyScopeDao().updateScopeMode("en", ScopeMode.SELECTED.storageKey)
        database.studyScopeDao().insertGroupIfAbsent("en", "ielts", "IELTS")
        database.studyScopeDao().insertGroupIfAbsent("en", "cet4", "CET-4")
        database.studyScopeDao().insertGroupIfAbsent("ja", "n5", "N5")
        database.studyScopeDao().selectGroups("en", listOf("ielts"))
        database.vocabularyMembershipDao().insertMemberships(
            listOf(
                VocabularyMembershipEntity("en", "cet4", "happy"),
                VocabularyMembershipEntity("en", "ielts", "happy"),
                VocabularyMembershipEntity("en", "ielts", "linger"),
                VocabularyMembershipEntity("ja", "n5", "残る"),
            ),
        )
        val dictionary = database.vocabularyDictionaryDao()
        dictionary.insertEntry(VocabularyEntryEntity("en", "linger", "linger", "linger"))
        dictionary.insertSenses(
            listOf(
                VocabularySenseEntity("en", "linger", 0, "verb", "停留", "/ˈlɪŋɡər/", null),
                VocabularySenseEntity("en", "linger", 1, "noun", "逗留", null, null),
            ),
        )
        dictionary.insertEntry(VocabularyEntryEntity("en", "happy", "happy", "happy"))
        dictionary.insertEntry(VocabularyEntryEntity("ja", "残る", "残る", "残る"))
        dictionary.insertSenses(
            listOf(
                VocabularySenseEntity("ja", "残る", 0, "verb", "留下", null, "のこる"),
            ),
        )
        val enHarborId = database.lexemeDao().lexemes()
            .single { it.externalUuid == "lex-en-2" }
            .lexemeId
        database.studyScopeDao().upsertPreference(
            enHarborId,
            StudyPreference.FORCE.storageKey,
        )
        database.studyScopeDao().upsertPreference(
            jaNokoru,
            StudyPreference.IGNORE.storageKey,
        )
        return enLinger
    }

    private suspend fun assemble(includeDictionaries: Boolean): MigrationPackageAssembly {
        val packager = MigrationAudioPackager(
            source = object : MigrationAudioExportSource {
                override suspend fun candidates() = emptyList<ExportedAudioCandidate>()
            },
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
            appIdentity = MigrationAppIdentity("1.13.0-device", 1_130L),
            now = { 1_700_000_000_000L },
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

    private fun rowCounts(): Map<String, Long> {
        val db = database.openHelper.readableDatabase
        return listOf(
            "lexemes",
            "vocabulary_entries",
            "vocabulary_senses",
            "vocabulary_groups",
            "vocabulary_memberships",
            "vocabulary_language_state",
            "lexeme_study_preferences",
            "user_overrides",
        ).associateWith { table ->
            db.query("SELECT COUNT(*) FROM $table", arrayOf<String>()).use { cursor ->
                cursor.moveToFirst()
                cursor.getLong(0)
            }
        }
    }
}
