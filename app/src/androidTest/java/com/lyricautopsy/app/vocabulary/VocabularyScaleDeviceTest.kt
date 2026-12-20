package com.lyricautopsy.app.vocabulary

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.search.SearchRepositoryImpl
import com.lyricautopsy.app.search.SearchResultKind
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 23 · large-library device checks on the real Room database.
 *
 * Uses the five rebuilt real fixture files (see RUNBOOK): `en-ipa.tsv`
 * (125,927 heads, 3.18 MB), `group-5000.csv` (5,000 members),
 * `group-300.csv` (300 members, 200 overlap + 100 new). Fixture files are read
 * from the app-specific external files directory (pushed with matching
 * SHA-256) so they never enter Git or the APK.
 *
 * Timings and counts are appended to `LA-v13-metrics.txt` in the same
 * directory and logged under the `VocabularyScale` tag for the runbook.
 */
@RunWith(AndroidJUnit4::class)
class VocabularyScaleDeviceTest {
    private lateinit var databaseName: String
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun createDatabase() {
        databaseName = "ticket23-scale-${UUID.randomUUID()}.db"
        database = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, databaseName)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
    }

    @After
    fun cleanUp() {
        if (::database.isInitialized) runCatching { database.close() }
        context.deleteDatabase(databaseName)
    }

    @Test
    fun largeIpaDictionaryImportsAndContextFirstSearchStaysCompleteAndResponsive() = runBlocking {
        // Seed active lyric contexts for happy and harbor before the import.
        seedHarborLine()
        val raw = readFixtureText("en-ipa.tsv")
        val fileBytes = raw.toByteArray(Charsets.UTF_8).size
        val configuration = VocabularyImportConfiguration(
            delimiter = VocabularyImportDelimiter.TSV,
            hasHeaders = false,
            uses = VocabularyImportUses(dictionary = true, membership = false),
            mapping = VocabularyColumnMapping(headword = 0, ipa = 1),
            defaultLanguage = SupportedLanguage.ENGLISH,
        )
        val previewStarted = System.currentTimeMillis()
        val preview = previewVocabularyImport(raw, configuration)
        val previewMs = System.currentTimeMillis() - previewStarted
        assertTrue("unexpected parse error: ${preview.parseError}", preview.parseError == null)
        assertTrue("unexpected blockers: ${preview.blockers}", preview.blockers.isEmpty())
        assertEquals(125_927, preview.validRowCount)
        assertEquals(125_927, preview.distinctHeadCount)
        val rejectedSummary = preview.rejectedRows.groupBy { it.reason }
            .mapValues { it.value.size }
        val duplicateRows = preview.validRowCount - preview.distinctHeadCount

        val dictionaryRepository = RoomVocabularyDictionaryImportRepository(database)
        val planStarted = System.currentTimeMillis()
        val plan = dictionaryRepository.plan(preview.validRows)
        val planMs = System.currentTimeMillis() - planStarted
        val applyStarted = System.currentTimeMillis()
        val outcome = dictionaryRepository.apply(plan)
        val applyMs = System.currentTimeMillis() - applyStarted
        assertTrue("dictionary apply failed: $outcome", outcome is VocabularyDictionaryApplyOutcome.Applied)
        val applied = outcome as VocabularyDictionaryApplyOutcome.Applied

        val entries = countRows("SELECT COUNT(*) FROM vocabulary_entries WHERE language = 'en'")
        val senses = countRows("SELECT COUNT(*) FROM vocabulary_senses WHERE language = 'en'")
        assertEquals(125_927L, entries)
        assertTrue("expected one or more senses per head, got $senses", senses >= 125_927L)
        assertEquals(125_927, applied.summary.additions)
        assertEquals(0, applied.summary.unresolved)

        // Whole-library search: contextual hits first, then quieter dictionary hits.
        val repository = SearchRepositoryImpl(database.searchDao())
        val searchStarted = System.currentTimeMillis()
        val results = repository.search("ha").first()
        val searchMs = System.currentTimeMillis() - searchStarted
        val vocabulary = results.filter { it.kind == SearchResultKind.LEXEME }
        val contextual = vocabulary.filter { it.hasActiveLyricContext }
        val quieter = vocabulary.filterNot { it.hasActiveLyricContext }
        assertEquals(listOf("happy", "harbor"), contextual.map { it.normalizedForm })
        assertTrue(contextual.all { it.activeSongCount == 1 })
        assertTrue("quieter results must follow contextual hits", vocabulary.take(2) == contextual)
        assertEquals("no duplicated vocabulary identities", vocabulary.size, vocabulary.distinctBy { "${it.language}/${it.normalizedForm}" }.size)
        // Every "ha" prefix head from the real dictionary is present exactly once.
        val expectedPrefixHeads = raw.lineSequence()
            .map { it.substringBefore('\t') }
            .filter { it.startsWith("ha") }
            .toList()
        assertEquals(1_861, expectedPrefixHeads.size)
        val vocabularyForms = vocabulary.mapNotNull { it.normalizedForm }.toSet()
        val missing = expectedPrefixHeads.filterNot { it in vocabularyForms }
        assertTrue("missing ha-prefix heads: ${missing.take(5)}", missing.isEmpty())
        assertTrue(quieter.all { it.activeSongCount == 0 && it.trackId == 0L })

        // A repeat of a small changed input updates in place and never duplicates.
        val patchPreview = previewVocabularyImport(
            "happy\t/ˈhæpiː/\n",
            configuration,
        )
        val patchPlan = dictionaryRepository.plan(patchPreview.validRows)
        val patchOutcome = dictionaryRepository.apply(patchPlan)
        assertTrue(patchOutcome is VocabularyDictionaryApplyOutcome.Applied)
        assertEquals(125_927L, countRows("SELECT COUNT(*) FROM vocabulary_entries WHERE language = 'en'"))
        val updatedIpa = database.openHelper.readableDatabase
            .query("SELECT ipa FROM vocabulary_senses WHERE language = 'en' AND normalizedForm = 'happy' AND meaning IS NULL LIMIT 1")
            .use { if (it.moveToFirst()) it.getString(0) else null }
        assertEquals("/ˈhæpiː/", updatedIpa)

        recordMetric(
            "large-dictionary device=${android.os.Build.MODEL} api=${android.os.Build.VERSION.SDK_INT} " +
                "fileBytes=$fileBytes rows=${preview.validRowCount} valid=${preview.validRowCount} " +
                "rejected=${preview.rejectedRows.size}$rejectedSummary duplicates=$duplicateRows " +
                "previewMs=$previewMs planMs=$planMs applyMs=$applyMs entries=$entries senses=$senses " +
                "searchMs=$searchMs results=${results.size} vocabulary=${vocabulary.size} " +
                "contextual=${contextual.size} quieter=${quieter.size}",
        )
        Log.i("VocabularyScale", "large dictionary preview=${previewMs}ms plan=${planMs}ms apply=${applyMs}ms search=${searchMs}ms")
        // Generous ceilings catch pathological regressions without being timing-flaky.
        assertTrue("preview took ${previewMs}ms", previewMs < 30_000)
        assertTrue("dictionary plan took ${planMs}ms", planMs < 180_000)
        assertTrue("dictionary apply took ${applyMs}ms", applyMs < 300_000)
        assertTrue("search took ${searchMs}ms", searchMs < 60_000)
    }

    @Test
    fun fiveThousandMemberIncrementCancelClearReloadWithRealFixtureFiles() = runBlocking {
        val group5000Text = readFixtureText("group-5000.csv")
        val group300Text = readFixtureText("group-300.csv")

        val destination = "设备验收词表"
        val config = VocabularyImportConfiguration(
            delimiter = VocabularyImportDelimiter.CSV,
            hasHeaders = true,
            uses = VocabularyImportUses(dictionary = false, membership = true),
            mapping = VocabularyColumnMapping(headword = 0),
            defaultLanguage = SupportedLanguage.ENGLISH,
            destinationGroup = destination,
        )
        val repository = RoomVocabularyMembershipRepository(database)

        // Preview 5,000 and cancel: nothing is written.
        val preview5000Started = System.currentTimeMillis()
        val preview5000 = previewVocabularyImport(group5000Text, config)
        val preview5000Ms = System.currentTimeMillis() - preview5000Started
        assertTrue("blockers: ${preview5000.blockers}", preview5000.blockers.isEmpty())
        assertEquals(5_000, preview5000.validRowCount)
        assertEquals(5_000, preview5000.distinctHeadCount)
        val cancelledPlan = repository.plan(preview5000.validRows)
        assertEquals(0L, countRows("SELECT COUNT(*) FROM vocabulary_memberships"))
        assertEquals(0L, countRows("SELECT COUNT(*) FROM vocabulary_groups"))

        // Apply the 5,000 list.
        val list5000Started = System.currentTimeMillis()
        val apply5000 = repository.apply(cancelledPlan)
        val apply5000Ms = System.currentTimeMillis() - list5000Started
        assertTrue("5000 apply failed: $apply5000", apply5000 is VocabularyMembershipApplyOutcome.Applied)
        assertEquals(5_000, (apply5000 as VocabularyMembershipApplyOutcome.Applied).summary.additions)
        assertEquals(5_000L, countRows("SELECT COUNT(*) FROM vocabulary_memberships"))

        // Preview 300 (200 overlapping + 100 new) and apply: 5,100 total.
        val preview300 = previewVocabularyImport(group300Text, config)
        assertEquals(300, preview300.validRowCount)
        assertEquals(300, preview300.distinctHeadCount)
        assertEquals(0, preview300.rejectedRowCount)
        val plan300Started = System.currentTimeMillis()
        val plan300 = repository.plan(preview300.validRows)
        val plan300Ms = System.currentTimeMillis() - plan300Started
        val apply300Started = System.currentTimeMillis()
        val apply300 = repository.apply(plan300)
        val apply300Ms = System.currentTimeMillis() - apply300Started
        assertTrue("300 apply failed: $apply300", apply300 is VocabularyMembershipApplyOutcome.Applied)
        val summary300 = (apply300 as VocabularyMembershipApplyOutcome.Applied).summary
        assertEquals(100, summary300.additions)
        assertEquals(200, summary300.unchanged)
        assertEquals(5_100L, countRows("SELECT COUNT(*) FROM vocabulary_memberships"))
        val groupKey = VocabularyGroupPolicy.normalizeKey(destination)
        val groupDisplay = database.openHelper.readableDatabase
            .query("SELECT displayName FROM vocabulary_groups WHERE language = 'en' AND groupKey = ?", arrayOf(groupKey))
            .use { if (it.moveToFirst()) it.getString(0) else null }
        assertEquals(destination, groupDisplay)

        // Group-only import writes no dictionary entries or learning records.
        assertEquals(0L, countRows("SELECT COUNT(*) FROM vocabulary_entries"))
        assertEquals(0L, countRows("SELECT COUNT(*) FROM vocabulary_senses"))
        assertEquals(0L, countRows("SELECT COUNT(*) FROM lexemes"))
        assertEquals(0L, countRows("SELECT COUNT(*) FROM occurrences"))
        val revisionAfterImport = database.openHelper.readableDatabase
            .query("SELECT dictionaryRevision FROM vocabulary_language_state WHERE language = 'en'")
            .use { if (it.moveToFirst()) it.getLong(0) else 0L }

        // Clear by name: definition survives, all 5,100 members are removed.
        val clearStarted = System.currentTimeMillis()
        val cleared = repository.clearGroup("en", groupKey)
        val clearMs = System.currentTimeMillis() - clearStarted
        assertTrue("clear failed: $cleared", cleared is VocabularyGroupClearOutcome.Cleared)
        assertEquals(5_100, (cleared as VocabularyGroupClearOutcome.Cleared).removedMembers)
        assertEquals(0L, countRows("SELECT COUNT(*) FROM vocabulary_memberships"))
        assertEquals(1L, countRows("SELECT COUNT(*) FROM vocabulary_groups WHERE language = 'en' AND groupKey = '$groupKey'"))

        // Reload the smaller list to reach 300; the old plan is stale after clear.
        val stale = repository.apply(plan300)
        assertTrue("plan built before clear must be stale: $stale", stale is VocabularyMembershipApplyOutcome.Stale)
        val reloadPlan = repository.plan(previewVocabularyImport(group300Text, config).validRows)
        val reloadStarted = System.currentTimeMillis()
        val reloaded = repository.apply(reloadPlan)
        val reloadMs = System.currentTimeMillis() - reloadStarted
        assertTrue("reload failed: $reloaded", reloaded is VocabularyMembershipApplyOutcome.Applied)
        assertEquals(300, (reloaded as VocabularyMembershipApplyOutcome.Applied).summary.additions)
        assertEquals(300L, countRows("SELECT COUNT(*) FROM vocabulary_memberships"))
        val revisionAfterAll = database.openHelper.readableDatabase
            .query("SELECT dictionaryRevision FROM vocabulary_language_state WHERE language = 'en'")
            .use { if (it.moveToFirst()) it.getLong(0) else 0L }
        assertEquals(revisionAfterImport, revisionAfterAll)

        recordMetric(
            "membership device=${android.os.Build.MODEL} api=${android.os.Build.VERSION.SDK_INT} " +
                "file5000Bytes=${group5000Text.toByteArray(Charsets.UTF_8).size} " +
                "file300Bytes=${group300Text.toByteArray(Charsets.UTF_8).size} " +
                "preview5000Ms=$preview5000Ms apply5000Ms=$apply5000Ms plan300Ms=$plan300Ms " +
                "apply300Ms=$apply300Ms additions300=${summary300.additions} unchanged300=${summary300.unchanged} " +
                "clearMs=$clearMs removed=$5100 reloadMs=$reloadMs final=300",
        )
        Log.i("VocabularyScale", "membership apply5000=${apply5000Ms}ms apply300=${apply300Ms}ms clear=${clearMs}ms reload=${reloadMs}ms")
        assertTrue("5000 apply took ${apply5000Ms}ms", apply5000Ms < 60_000)
        assertTrue("300 apply took ${apply300Ms}ms", apply300Ms < 30_000)
    }

    /**
     * The connected-test task reinstalls the APK, which clears app-private
     * storage. The five verified fixtures stay in the public
     * Download/LA-v13 folder; the instrumentation shell reads them through
     * `cat`, so the app process needs no broad storage permission.
     */
    private fun readFixtureText(name: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation()
            .uiAutomation.executeShellCommand("cat /sdcard/Download/LA-v13/$name")
        val text = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        assertTrue(
            "Missing or empty fixture /sdcard/Download/LA-v13/$name " +
                "(push the five SHA-256 verified LA-v13 files first)",
            text.isNotBlank(),
        )
        return text
    }

    private suspend fun seedHarborLine() {
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "scale-song-${System.nanoTime()}",
                title = "Scale Fixture",
                artist = "Fixture",
                durationMs = 4_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "scale-fp-${System.nanoTime()}",
                createdAt = 1_000L,
            ),
        )
        val versionUuid = requireNotNull(trackDao.activeVersionUuidFor(trackId))
        val text = "Happy harbor"
        trackDao.insertLyricLinesForVersion(
            trackId,
            versionUuid,
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 1,
                    rawStartTimeMs = 0L,
                    rawEndTimeMs = 4_000L,
                    rawLineNumber = 1,
                    rawText = text,
                    startTimeMs = 0L,
                    endTimeMs = 4_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = text,
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = "en|Happy harbor|1",
                ),
            ),
        )
        val lineId = database.lexemeDao().lyricLinesForVersion(trackId, versionUuid).single().lyricLineId
        val lexemeDao = database.lexemeDao()
        val happyId = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = "scale-happy", language = "en", normalizedForm = "happy",
                displayForm = "happy", partOfSpeech = null, ipa = null, reading = null,
                baseMeaning = null, meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1_000L,
            ),
        )
        val harborId = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = "scale-harbor", language = "en", normalizedForm = "harbor",
                displayForm = "harbor", partOfSpeech = null, ipa = null, reading = null,
                baseMeaning = null, meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1_000L,
            ),
        )
        lexemeDao.insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = happyId, lyricLineId = lineId, language = "en",
                    surface = "Happy", utf16Start = 0, utf16End = 5,
                    contextualMeaning = null, provenance = null, createdAt = 1_000L,
                ),
                OccurrenceEntity(
                    lexemeId = harborId, lyricLineId = lineId, language = "en",
                    surface = "harbor", utf16Start = 6, utf16End = 12,
                    contextualMeaning = null, provenance = null, createdAt = 1_000L,
                ),
            ),
        )
    }

    private fun countRows(sql: String): Long =
        database.openHelper.readableDatabase.query(sql).use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }

    private fun recordMetric(line: String) {
        Log.i("VocabularyScale", line)
        val dir = context.getExternalFilesDir(null) ?: return
        File(dir, "LA-v13-metrics.txt").appendText(line + "\n", Charsets.UTF_8)
    }
}
