package com.lyricautopsy.app.migration

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LanguagePackCatalog
import com.lyricautopsy.app.data.LanguagePackEntity
import com.lyricautopsy.app.data.LanguagePackInstallationState
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.library.LineKey
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T16.3 end-to-end against real Room: seed one English and one Japanese lexeme,
 * each with its own occurrence pointing at a real lyric line (stable line key),
 * plus two language-pack descriptors (one INSTALLED, one MISSING), export through
 * the read-only DAO seam and round-trip everything through T16.1's Manifest.
 *
 * Two things this test exists to prove: the two languages stay distinguishable
 * after the round trip, and exporting writes nothing — the full raw snapshot is
 * compared before and after.
 */
@RunWith(AndroidJUnit4::class)
class MigrationLexemeExportDeviceTest {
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
    fun englishAndJapaneseLexemesSurviveTheMigrationPackageRoundTrip() = runBlocking {
        val trackId = seedSong()
        seedLyricLines(trackId)
        val activeVersion = requireNotNull(database.trackLyricStateDao().activeVersionUuid(trackId))
        val lines = database.lexemeDao().lyricLinesForVersion(trackId, activeVersion)
        val englishLine = lines.first { it.language == "en" }
        val japaneseLine = lines.first { it.language == "ja" }
        seedLexemes(englishLine, japaneseLine)
        seedLanguagePacks()

        val dao = database.migrationLexemeExportDao()
        val before = dao.snapshot()
        assertEquals(0, before.orphanOccurrenceCount)
        assertEquals(2, before.lexemes.size)
        assertEquals(2, before.occurrences.size)
        assertEquals(2, before.languagePacks.size)

        val exported = RoomMigrationLexemeExportSource(dao).snapshot()
        val sections = MigrationLexemeExport.sectionsOf(exported)
        val summary = MigrationDataSummary.fromSections(sections)!!
        assertEquals(2, summary.lexemes)
        assertEquals(2, summary.occurrences)
        assertEquals(2, summary.languagePacks)
        assertEquals(0, summary.tracks)

        val packageValue = MigrationPackage(
            manifest = MigrationManifest(
                exportedAt = 1_700_000_000_000L,
                appVersionName = "1.0",
                appVersionCode = 1L,
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary,
                mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
            ),
            sections = sections,
        )
        val text = when (val result = MigrationManifestCodec.encode(packageValue)) {
            is MigrationPackageEncode.Valid -> result.text
            is MigrationPackageEncode.Rejected -> throw AssertionError(result.reason)
        }
        val decodedPackage = when (val result = MigrationManifestCodec.decode(text)) {
            is MigrationPackageDecode.Valid -> result.migrationPackage
            is MigrationPackageDecode.Rejected -> throw AssertionError(result.reason)
        }
        assertFalse(decodedPackage.isEmpty())
        assertTrue(
            MigrationChecksums.verify(
                decodedPackage.sections,
                decodedPackage.manifest.checksums,
            ).isEmpty(),
        )

        val restored = MigrationLexemeExport.decodeSnapshot(decodedPackage.sections)
        assertEquals(exported, restored)

        // Local row ids must not appear anywhere in the exported text.
        val sectionText = decodedPackage.sections.values.joinToString("\n")
        listOf("\"lexemeId\"", "\"lyricLineId\"", "\"occurrenceId\":").forEach { forbidden ->
            assertFalse("exported a local row id: $forbidden", sectionText.contains(forbidden))
        }

        // AC1 — stable identity, language and head form are preserved.
        val english = restored.lexemes.first { it.language == "en" }
        assertEquals(EN_UUID, english.externalUuid)
        assertEquals("sake", english.normalizedForm)
        assertEquals("sake", english.displayForm)
        assertEquals("noun", english.partOfSpeech)
        assertEquals("/ˈsɑːkeɪ/", english.ipa)
        assertNull(english.reading)
        assertEquals("日本清酒", english.baseMeaning)
        assertEquals(LexemeProvenance.DICTIONARY.storageKey, english.meaningSource)
        assertEquals(1_700_000_000_000L, english.createdAt)

        // AC4 — the Japanese lexeme is its own row, with its own identity and
        // kana reading; nothing about it is folded into (or derived from) English.
        val japanese = restored.lexemes.first { it.language == "ja" }
        assertEquals(JA_UUID, japanese.externalUuid)
        assertEquals("酒", japanese.normalizedForm)
        assertEquals("酒", japanese.displayForm)
        assertEquals("名詞", japanese.partOfSpeech)
        assertNull(japanese.ipa)
        assertEquals("さけ", japanese.reading)
        assertEquals("清酒", japanese.baseMeaning)
        assertEquals(1_700_000_000_500L, japanese.createdAt)
        assertNotEquals(english.externalUuid, japanese.externalUuid)
        assertEquals(listOf("en", "ja"), restored.lexemes.map { it.language })

        // AC2 — surface, offsets, contextual meaning, provenance and the stable
        // line reference are preserved per occurrence, per language.
        val englishOccurrence = restored.occurrences.first { it.language == "en" }
        assertEquals(EN_UUID, englishOccurrence.lexemeUuid)
        assertEquals(TRACK_UUID, englishOccurrence.trackUuid)
        assertEquals(LineKey.of("en", "I took a sip of sake", 1), englishOccurrence.lineKey)
        assertEquals("sake", englishOccurrence.surface)
        assertEquals(15, englishOccurrence.utf16Start)
        assertEquals(19, englishOccurrence.utf16End)
        assertEquals("日本清酒", englishOccurrence.contextualMeaning)
        assertEquals(LexemeProvenance.DICTIONARY.storageKey, englishOccurrence.provenance)
        assertEquals(1_700_000_002_000L, englishOccurrence.createdAt)

        val japaneseOccurrence = restored.occurrences.first { it.language == "ja" }
        assertEquals(JA_UUID, japaneseOccurrence.lexemeUuid)
        assertEquals(TRACK_UUID, japaneseOccurrence.trackUuid)
        assertEquals(LineKey.of("ja", "酒を飲む", 1), japaneseOccurrence.lineKey)
        assertEquals("酒", japaneseOccurrence.surface)
        assertEquals(0, japaneseOccurrence.utf16Start)
        assertEquals(1, japaneseOccurrence.utf16End)
        assertNull(japaneseOccurrence.contextualMeaning)
        assertNull(japaneseOccurrence.provenance)
        assertEquals(1_700_000_002_500L, japaneseOccurrence.createdAt)

        // AC3 — version, size, licence and installation state are preserved,
        // including a pack that is explicitly not installed.
        val packs = restored.languagePacks.associateBy { it.language }
        assertEquals(
            LanguagePackCatalog.descriptors(1_700_000_000_000L).first().version,
            packs.getValue("en").version,
        )
        assertEquals(LanguagePackCatalog.ENGLISH_CORE_LICENSE, packs.getValue("en").license)
        assertEquals(LanguagePackCatalog.ENGLISH_CORE_SIZE_BYTES, packs.getValue("en").sizeBytes)
        assertEquals(
            LanguagePackInstallationState.INSTALLED.storageKey,
            packs.getValue("en").installationState,
        )
        assertEquals("0.1.0-placeholder", packs.getValue("ja").version)
        assertEquals(LanguagePackCatalog.PLACEHOLDER_LICENSE, packs.getValue("ja").license)
        assertEquals(4_096L, packs.getValue("ja").sizeBytes)
        assertEquals(
            LanguagePackInstallationState.MISSING.storageKey,
            packs.getValue("ja").installationState,
        )
        assertEquals(1_700_000_000_100L, packs.getValue("ja").updatedAt)

        // The export path is read-only: the visible data snapshot is equal
        // before and after. (This only proves the visible values did not
        // change — rewriting a table with the same values would also pass.)
        assertEquals(before, dao.snapshot())
    }

    private suspend fun seedSong(): Long = database.trackDao().insertTrack(
        TrackEntity(
            externalUuid = TRACK_UUID,
            title = "Song A",
            artist = "Artist A",
            durationMs = 210_000L,
            primaryLanguage = "en",
            isMixedLanguage = true,
            sourceFingerprint = "fingerprint-a",
            createdAt = 1_700_000_000_000L,
        ),
    )

    private suspend fun seedLyricLines(trackId: Long) {
        database.trackDao().insertLyricLines(
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 1,
                    rawStartTimeMs = 12_000L,
                    rawEndTimeMs = 15_000L,
                    rawLineNumber = 7,
                    rawText = "[00:12.00]I took a sip of sake",
                    startTimeMs = 12_500L,
                    endTimeMs = 16_000L,
                    timingSource = LyricTimingSource.RAW.storageKey,
                    normalizedText = "I took a sip of sake",
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = LineKey.of("en", "I took a sip of sake", 1),
                ),
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 2,
                    rawStartTimeMs = 20_000L,
                    rawEndTimeMs = 23_000L,
                    rawLineNumber = 8,
                    rawText = "[00:20.00]酒を飲む",
                    startTimeMs = 20_000L,
                    endTimeMs = 23_000L,
                    timingSource = LyricTimingSource.RAW.storageKey,
                    normalizedText = "酒を飲む",
                    language = "ja",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = LineKey.of("ja", "酒を飲む", 1),
                ),
            ),
        )
    }

    private suspend fun seedLexemes(englishLine: LyricLineEntity, japaneseLine: LyricLineEntity) {
        val lexemeDao = database.lexemeDao()
        val englishId = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = EN_UUID,
                language = "en",
                normalizedForm = "sake",
                displayForm = "sake",
                partOfSpeech = "noun",
                ipa = "/ˈsɑːkeɪ/",
                reading = null,
                baseMeaning = "日本清酒",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1_700_000_000_000L,
            ),
        )
        val japaneseId = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = JA_UUID,
                language = "ja",
                normalizedForm = "酒",
                displayForm = "酒",
                partOfSpeech = "名詞",
                ipa = null,
                reading = "さけ",
                baseMeaning = "清酒",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1_700_000_000_500L,
            ),
        )
        lexemeDao.insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = englishId,
                    lyricLineId = englishLine.lyricLineId,
                    language = "en",
                    surface = "sake",
                    utf16Start = 15,
                    utf16End = 19,
                    contextualMeaning = "日本清酒",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 1_700_000_002_000L,
                ),
                OccurrenceEntity(
                    lexemeId = japaneseId,
                    lyricLineId = japaneseLine.lyricLineId,
                    language = "ja",
                    surface = "酒",
                    utf16Start = 0,
                    utf16End = 1,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = 1_700_000_002_500L,
                ),
            ),
        )
    }

    private suspend fun seedLanguagePacks() {
        database.languagePackDao().insertIfAbsent(
            listOf(
                LanguagePackCatalog.descriptors(1_700_000_000_000L).first(),
                // A pack that is not installed: the state must stay visible
                // instead of being smoothed into INSTALLED by the export.
                LanguagePackEntity(
                    language = "ja",
                    version = "0.1.0-placeholder",
                    sizeBytes = 4_096L,
                    license = LanguagePackCatalog.PLACEHOLDER_LICENSE,
                    installationState =
                    LanguagePackInstallationState.MISSING.storageKey,
                    updatedAt = 1_700_000_000_100L,
                ),
            ),
        )
    }

    private companion object {
        const val EN_UUID = "lexeme-en-sake"
        const val JA_UUID = "lexeme-ja-sake"
        const val TRACK_UUID = "track-stable-uuid"
    }
}
