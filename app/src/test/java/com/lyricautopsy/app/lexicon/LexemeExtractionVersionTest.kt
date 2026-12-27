package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.data.LanguagePackEntity
import com.lyricautopsy.app.data.LanguagePackInstallationState
import com.lyricautopsy.app.data.LanguagePackRepository
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.OccurrenceSpanRow
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeWrite
import com.lyricautopsy.app.data.LexemeWriteOutcome
import com.lyricautopsy.app.data.LexemeWriteRejectionReason
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PendingLexemeExtractionEntity
import com.lyricautopsy.app.data.RecognitionDefaultViolation
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.review.LexemeCountByLanguage
import com.lyricautopsy.app.review.ReviewLexemeContext
import com.lyricautopsy.app.review.ReviewLexemeEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 11 JVM contract for version-targeted extraction. A small in-memory
 * [LexemeDao] exercises the production default `upsertLexemesForVersion`
 * (active-version + line-ownership guards, idempotent writes) without Room.
 */
class LexemeExtractionVersionTest {
    private val trackId = 1L
    private val versionA = "version-a"
    private val versionB = "version-b"

    @Test
    fun extractionReadsAndWritesOnlyTheTargetVersion() = runBlocking {
        val dao = FakeLexemeDao()
        dao.addTrack(trackId, active = versionA)
        dao.addLine(trackId, versionA, id = 10L, order = 1, text = "Every memory seems to linger in the dark.", language = "en")
        dao.addLine(trackId, versionB, id = 20L, order = 1, text = "昨日の約束が胸に残っている。", language = "ja")
        val service = service(dao)

        val first = service.extractTrack(trackId, versionA, now = 100L)
        first as LexemeExtractionResult.Extracted
        assertEquals(1, first.lineCount)
        assertTrue(first.occurrenceCount > 0)
        assertEquals(setOf(10L), dao.occurrences().map { it.lyricLineId }.toSet())
        assertTrue(dao.lexemes().isNotEmpty())
        assertTrue(dao.lexemes().all { it.language == "en" })

        // Re-running the same version is idempotent: no new occurrences.
        val again = service.extractTrack(trackId, versionA, now = 200L)
        again as LexemeExtractionResult.Extracted
        assertEquals(0, again.occurrenceCount)
        assertEquals(first.occurrenceCount, dao.occurrences().size)

        // Extract the other version after activation: its occurrences target its
        // own lines; the old version's extracted knowledge is kept untouched.
        dao.activate(trackId, versionB)
        val second = service.extractTrack(trackId, versionB, now = 300L)
        second as LexemeExtractionResult.Extracted
        assertEquals(1, second.lineCount)
        assertTrue(second.occurrenceCount > 0)
        assertEquals(
            setOf(10L, 20L),
            dao.occurrences().map { it.lyricLineId }.toSet(),
        )
        assertEquals(20L, dao.occurrences().maxOf { it.lyricLineId })
        // Cross-language lexemes never merge: the Japanese line yields ja rows.
        assertTrue(dao.lexemes().any { it.language == "ja" })
    }

    @Test
    fun supersededVersionWriteIsRejectedWithoutAnyLexemeOrOccurrence() = runBlocking {
        val dao = FakeLexemeDao()
        dao.addTrack(trackId, active = versionA)
        dao.addLine(trackId, versionA, id = 10L, order = 1, text = "Every memory seems to linger in the dark.", language = "en")
        dao.addLine(trackId, versionB, id = 20L, order = 1, text = "I still linger in the silence.", language = "en")
        // Simulates a switch committed while extraction is reading/computing.
        dao.afterReadLines = { dao.activate(trackId, versionB) }
        val service = service(dao)

        val result = service.extractTrack(trackId, versionA, now = 100L)

        assertEquals(LexemeExtractionResult.VersionNotActive(trackId, versionA), result)
        assertTrue(dao.lexemes().isEmpty())
        assertTrue(dao.occurrences().isEmpty())
    }

    @Test
    fun deletedVersionWriteIsRejectedWithoutAnyLexemeOrOccurrence() = runBlocking {
        val dao = FakeLexemeDao()
        dao.addTrack(trackId, active = versionA)
        dao.addLine(trackId, versionA, id = 10L, order = 1, text = "Every memory seems to linger in the dark.", language = "en")
        dao.addLine(trackId, versionB, id = 20L, order = 1, text = "I still linger in the silence.", language = "en")
        dao.afterReadLines = {
            // Target version is superseded and then removed before the write.
            dao.activate(trackId, versionB)
            dao.deleteVersion(trackId, versionA)
        }
        val service = service(dao)

        val result = service.extractTrack(trackId, versionA, now = 100L)

        assertEquals(LexemeExtractionResult.VersionNotActive(trackId, versionA), result)
        assertTrue(dao.lexemes().isEmpty())
        assertTrue(dao.occurrences().isEmpty())
    }

    @Test
    fun inactiveOrUnknownVersionIsRejectedBeforeReading() = runBlocking {
        val dao = FakeLexemeDao()
        dao.addTrack(trackId, active = versionA)
        dao.addLine(trackId, versionA, id = 10L, order = 1, text = "Every memory seems to linger in the dark.", language = "en")
        dao.addLine(trackId, versionB, id = 20L, order = 1, text = "I still linger in the silence.", language = "en")
        val service = service(dao)

        assertEquals(
            LexemeExtractionResult.VersionNotActive(trackId, versionB),
            service.extractTrack(trackId, versionB, now = 100L),
        )
        assertEquals(
            LexemeExtractionResult.VersionNotActive(trackId, "missing"),
            service.extractTrack(trackId, "missing", now = 100L),
        )
        assertEquals(
            LexemeExtractionResult.VersionNotActive(trackId, ""),
            service.extractTrack(trackId, "", now = 100L),
        )
        assertTrue(dao.lexemes().isEmpty())
        assertTrue(dao.occurrences().isEmpty())
    }

    @Test
    fun upsertRejectsLinesOutsideTheTargetVersionBeforeWriting() = runBlocking {
        val dao = FakeLexemeDao()
        dao.addTrack(trackId, active = versionA)
        dao.addLine(trackId, versionA, id = 10L, order = 1, text = "linger", language = "en")
        dao.addLine(trackId, versionB, id = 20L, order = 1, text = "linger", language = "en")
        val write = LexemeWrite(
            lexeme = LexemeEntity(
                externalUuid = "uuid-linger",
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                partOfSpeech = "verb",
                ipa = null,
                baseMeaning = null,
                meaningSource = null,
                createdAt = 1L,
            ),
            occurrences = listOf(
                OccurrenceEntity(
                    lexemeId = 0L,
                    lyricLineId = 20L, // belongs to version B, not the target A
                    language = "en",
                    surface = "linger",
                    utf16Start = 0,
                    utf16End = 6,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = 1L,
                ),
            ),
        )

        val outcome = dao.upsertLexemesForVersion(trackId, versionA, listOf(write))

        assertEquals(
            LexemeWriteOutcome.Rejected(LexemeWriteRejectionReason.LINE_NOT_IN_VERSION),
            outcome,
        )
        assertTrue(dao.lexemes().isEmpty())
        assertTrue(dao.occurrences().isEmpty())
    }

    @Test
    fun lineOutsideTargetVersionRejectionReturnsVersionNotActiveWithoutThrowingOrWriting() = runBlocking {
        val dao = FakeLexemeDao()
        dao.addTrack(trackId, active = versionA)
        dao.addLine(trackId, versionA, id = 10L, order = 1, text = "I still linger in the silence.", language = "en")
        // The write-time guard reports a line outside the target version; the
        // service must surface it as a result, never crash the UI LaunchedEffect.
        dao.rejectWriteWith = LexemeWriteRejectionReason.LINE_NOT_IN_VERSION
        val service = service(dao)

        val result = service.extractTrack(trackId, versionA, now = 100L)

        assertEquals(LexemeExtractionResult.VersionNotActive(trackId, versionA), result)
        assertTrue(dao.lexemes().isEmpty())
        assertTrue(dao.occurrences().isEmpty())
    }

    @Test
    fun missingLanguagePackIsWritableNothingAndRetrySucceedsAfterInstall() = runBlocking {
        val dao = FakeLexemeDao()
        dao.addTrack(trackId, active = versionA)
        dao.addLine(trackId, versionA, id = 10L, order = 1, text = "Every memory seems to linger in the dark.", language = "en")
        val packs = FakeLanguagePackRepository(installed = emptySet())
        val service = LexemeExtractionService(dao, packs, LanguagePackRegistry())

        val blocked = service.extractTrack(trackId, versionA, now = 100L)
        assertEquals(
            LexemeExtractionResult.LanguagePackNotInstalled(SupportedLanguage.ENGLISH),
            blocked,
        )
        assertTrue(dao.lexemes().isEmpty())
        assertTrue(dao.occurrences().isEmpty())

        packs.install("en")
        val retried = service.extractTrack(trackId, versionA, now = 200L)
        retried as LexemeExtractionResult.Extracted
        assertTrue(retried.occurrenceCount > 0)
        assertTrue(dao.lexemes().any { it.normalizedForm == "linger" })
    }

    @Test
    fun switchingBackAndForthNeverDuplicatesOccurrences() = runBlocking {
        val dao = FakeLexemeDao()
        dao.addTrack(trackId, active = versionA)
        dao.addLine(trackId, versionA, id = 10L, order = 1, text = "Every memory seems to linger in the dark.", language = "en")
        dao.addLine(trackId, versionB, id = 20L, order = 1, text = "I still linger in the silence.", language = "en")
        val service = service(dao)

        service.extractTrack(trackId, versionA, now = 1L)
        val afterA = dao.occurrences().size
        dao.activate(trackId, versionB)
        service.extractTrack(trackId, versionB, now = 2L)
        val afterB = dao.occurrences().size
        dao.activate(trackId, versionA)
        val backToA = service.extractTrack(trackId, versionA, now = 3L) as LexemeExtractionResult.Extracted
        dao.activate(trackId, versionB)
        val backToB = service.extractTrack(trackId, versionB, now = 4L) as LexemeExtractionResult.Extracted

        assertEquals(0, backToA.occurrenceCount)
        assertEquals(0, backToB.occurrenceCount)
        assertEquals(afterB, dao.occurrences().size)
        assertTrue(afterB > afterA)
        // "linger" stays one shared review unit across both versions.
        assertEquals(1, dao.lexemes().count { it.normalizedForm == "linger" })
    }

    private fun service(dao: FakeLexemeDao): LexemeExtractionService =
        LexemeExtractionService(
            lexemeDao = dao,
            languagePackRepository = FakeLanguagePackRepository(installed = setOf("en", "ja")),
            registry = LanguagePackRegistry(),
        )

    private class FakeLanguagePackRepository(installed: Set<String>) : LanguagePackRepository {
        private val descriptors = MutableStateFlow(
            com.lyricautopsy.app.data.LanguagePackCatalog.descriptors(1L).map { pack ->
                if (pack.language in installed) {
                    pack
                } else {
                    pack.copy(installationState = LanguagePackInstallationState.MISSING.storageKey)
                }
            },
        )

        override val packs: Flow<List<LanguagePackEntity>> = descriptors

        override suspend fun ensureSeeded(): Result<Unit> = Result.success(Unit)

        fun install(tag: String) {
            descriptors.value = descriptors.value.map { pack ->
                if (pack.language == tag) {
                    pack.copy(installationState = LanguagePackInstallationState.INSTALLED.storageKey)
                } else {
                    pack
                }
            }
        }
    }

    /**
     * Minimal in-memory store with the same identity rules as Room: one lexeme
     * per `(language, normalizedForm)`, one occurrence per
     * `(lexemeId, lyricLineId, utf16Start)`; inherits the production
     * `upsertLexemesForVersion` transaction body from [LexemeDao].
     */
    private class FakeLexemeDao : LexemeDao {
        private class TrackState(
            var activeVersion: String? = null,
            val versions: MutableSet<String> = mutableSetOf(),
        )

        private val tracks = mutableMapOf<Long, TrackState>()
        private val lines = mutableListOf<LyricLineEntity>()
        private val lexemeRows = mutableListOf<LexemeEntity>()
        private val occurrenceRows = mutableListOf<OccurrenceEntity>()
        private var nextLexemeId = 1L
        private var nextOccurrenceId = 1L

        /** Hook fired after lines are read, before the guarded write starts. */
        var afterReadLines: (() -> Unit)? = null

        /** When set, the guarded write is refused with this reason instead of running. */
        var rejectWriteWith: LexemeWriteRejectionReason? = null

        override suspend fun upsertLexemesForVersion(
            trackId: Long,
            versionUuid: String,
            writes: List<LexemeWrite>,
        ): LexemeWriteOutcome {
            rejectWriteWith?.let { return LexemeWriteOutcome.Rejected(it) }
            return super<LexemeDao>.upsertLexemesForVersion(trackId, versionUuid, writes)
        }

        fun addTrack(trackId: Long, active: String) {
            tracks[trackId] = TrackState(activeVersion = active, versions = mutableSetOf(active))
        }

        fun addLine(
            trackId: Long,
            versionUuid: String,
            id: Long,
            order: Int,
            text: String,
            language: String,
        ) {
            val state = tracks.getValue(trackId)
            state.versions += versionUuid
            lines += LyricLineEntity(
                lyricLineId = id,
                trackId = trackId,
                versionUuid = versionUuid,
                lineOrder = order,
                rawStartTimeMs = order * 1_000L,
                rawEndTimeMs = null,
                rawLineNumber = order,
                rawText = text,
                startTimeMs = order * 1_000L,
                endTimeMs = (order + 1) * 1_000L,
                timingSource = LyricTimingSource.DERIVED.storageKey,
                normalizedText = text,
                language = language,
                inlineTimingMs = null,
                validityState = LyricLineValidityState.VALID.storageKey,
                lineKey = "$language|$text|1",
            )
        }

        fun activate(trackId: Long, versionUuid: String) {
            val state = tracks.getValue(trackId)
            require(versionUuid in state.versions)
            state.activeVersion = versionUuid
        }

        fun deleteVersion(trackId: Long, versionUuid: String) {
            val state = tracks.getValue(trackId)
            check(state.activeVersion != versionUuid)
            state.versions -= versionUuid
            lines.removeAll { it.trackId == trackId && it.versionUuid == versionUuid }
        }

        override suspend fun lyricLinesForVersion(
            trackId: Long,
            versionUuid: String,
        ): List<LyricLineEntity> {
            val result = lines
                .filter { it.trackId == trackId && it.versionUuid == versionUuid }
                .sortedWith(compareBy({ it.lineOrder }, { it.lyricLineId }))
            afterReadLines?.invoke()
            return result
        }

        override suspend fun isVersionActive(trackId: Long, versionUuid: String): Boolean {
            val state = tracks[trackId] ?: return false
            return state.activeVersion == versionUuid && versionUuid in state.versions
        }

        private val pendingRows = mutableSetOf<Pair<String, String>>()

        override suspend fun pendingExtractionLanguages(versionUuid: String): List<String> =
            pendingRows.filter { it.first == versionUuid }.map { it.second }.sorted()

        override suspend fun hasPendingExtraction(versionUuid: String, language: String): Boolean =
            (versionUuid to language) in pendingRows

        override suspend fun insertPendingExtractions(pending: List<PendingLexemeExtractionEntity>) {
            pending.forEach { pendingRows += it.versionUuid to it.language }
        }

        override suspend fun deletePendingExtraction(versionUuid: String, language: String): Int =
            if (pendingRows.remove(versionUuid to language)) 1 else 0

        override suspend fun dictionaryRevisionFor(language: String): Long? = 0L

        override suspend fun importedHeadwordsFor(language: String): List<String> = emptyList()

        override suspend fun learnerCreatedHeadwordsFor(language: String): List<String> =
            lexemeRows.filter { it.language == language && it.learnerCreated }
                .map { it.normalizedForm }
                .distinct()
                .sorted()

        override suspend fun updateRecallCue(lexemeId: Long, cue: String?): Int = 0

        override fun observeImportedSenseRows(language: String, normalizedForm: String): kotlinx.coroutines.flow.Flow<List<com.lyricautopsy.app.data.VocabularyImportedSenseRow>> = kotlinx.coroutines.flow.flowOf(emptyList())

        override fun observeHeadwordGroups(language: String, normalizedForm: String): kotlinx.coroutines.flow.Flow<List<String>> = kotlinx.coroutines.flow.flowOf(emptyList())

        override suspend fun countLyricLinesInVersion(
            trackId: Long,
            versionUuid: String,
            lyricLineIds: List<Long>,
        ): Int = lines.count {
            it.trackId == trackId && it.versionUuid == versionUuid && it.lyricLineId in lyricLineIds
        }

        override suspend fun findDesignatedLexeme(
            language: String,
            normalizedForm: String,
        ): LexemeEntity? = lexemeRows.firstOrNull {
            it.language == language && it.normalizedForm == normalizedForm &&
                it.recognitionDefault == 1
        }

        override suspend fun lexemesForHeadword(
            language: String,
            normalizedForm: String,
        ): List<LexemeEntity> = lexemeRows
            .filter { it.language == language && it.normalizedForm == normalizedForm }
            .sortedBy { it.lexemeId }

        override suspend fun lexemeById(id: Long): LexemeEntity? =
            lexemeRows.firstOrNull { it.lexemeId == id }

        override suspend fun findLexeme(language: String, normalizedForm: String): LexemeEntity? {
            val designated = findDesignatedLexeme(language, normalizedForm)
            if (designated != null) return designated
            check(lexemesForHeadword(language, normalizedForm).isEmpty()) {
                "No recognition default for $language/$normalizedForm"
            }
            return null
        }

        override suspend fun recognitionDefaultViolations(): List<RecognitionDefaultViolation> =
            lexemeRows.groupBy { it.language to it.normalizedForm }.mapNotNull { (key, rows) ->
                val defaults = rows.count { it.recognitionDefault == 1 }
                val invalid = rows.any { it.recognitionDefault != null && it.recognitionDefault != 1 }
                if (defaults != 1 || invalid) {
                    RecognitionDefaultViolation(key.first, key.second)
                } else {
                    null
                }
            }

        override suspend fun findByExternalUuid(externalUuid: String): LexemeEntity? =
            lexemeRows.firstOrNull { it.externalUuid == externalUuid }

        override suspend fun lexemes(): List<LexemeEntity> = lexemeRows.sortedBy { it.lexemeId }

        override suspend fun occurrencesForLine(lyricLineId: Long): List<OccurrenceEntity> =
            occurrenceRows.filter { it.lyricLineId == lyricLineId }.sortedBy { it.utf16Start }

        override suspend fun occurrences(): List<OccurrenceEntity> = occurrenceRows.sortedBy { it.occurrenceId }

        override suspend fun insertLexemeRow(lexeme: LexemeEntity): Long {
            if (findLexeme(lexeme.language, lexeme.normalizedForm) != null) return -1L
            if (lexemeRows.any { it.externalUuid == lexeme.externalUuid }) return -1L
            val id = nextLexemeId++
            lexemeRows += lexeme.copy(lexemeId = id)
            return id
        }

        override suspend fun refreshLexemeDictionaryFields(
            lexemeId: Long,
            displayForm: String,
            partOfSpeech: String?,
            ipa: String?,
            reading: String?,
            baseMeaning: String?,
            meaningSource: String?,
        ) {
            val index = lexemeRows.indexOfFirst { it.lexemeId == lexemeId }
            if (index < 0) return
            lexemeRows[index] = lexemeRows[index].copy(
                displayForm = displayForm,
                partOfSpeech = partOfSpeech,
                ipa = ipa,
                reading = reading,
                baseMeaning = baseMeaning,
                meaningSource = meaningSource,
            )
        }

        override suspend fun deleteOccurrence(occurrenceId: Long): Int {
            val before = occurrenceRows.size
            occurrenceRows.removeAll { it.occurrenceId == occurrenceId }
            return before - occurrenceRows.size
        }

        override suspend fun spanHasLegacySlot(
            lyricLineId: Long,
            utf16Start: Int,
            utf16End: Int,
        ): Boolean = occurrenceRows.any {
            it.lyricLineId == lyricLineId && it.utf16Start == utf16Start &&
                it.utf16End == utf16End && it.legacySpanSlot != 0L
        }

        override suspend fun occurrencesAtSpan(
            lyricLineId: Long,
            utf16Start: Int,
            utf16End: Int,
        ): List<OccurrenceEntity> = occurrenceRows
            .filter {
                it.lyricLineId == lyricLineId && it.utf16Start == utf16Start &&
                    it.utf16End == utf16End
            }
            .sortedWith(compareBy({ it.legacySpanSlot }, { it.occurrenceId }))

        override suspend fun insertOccurrenceRows(occurrences: List<OccurrenceEntity>): List<Long> =
            occurrences.map { occurrence ->
                val duplicate = occurrenceRows.any {
                    it.lexemeId == occurrence.lexemeId &&
                        it.lyricLineId == occurrence.lyricLineId &&
                        it.utf16Start == occurrence.utf16Start
                }
                if (duplicate) {
                    -1L
                } else {
                    val id = nextOccurrenceId++
                    occurrenceRows += occurrence.copy(occurrenceId = id)
                    id
                }
            }

        override fun observeHeadword(id: Long): Flow<LexemeEntity?> =
            flowOf(lexemeRows.firstOrNull { it.lexemeId == id })

        override fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>> = flowOf(emptyList())

        override fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>> = flowOf(emptyList())

        override fun observeLexemeContexts(
            lexemeId: Long,
            languageTag: String,
        ): Flow<List<ReviewLexemeContext>> = flowOf(emptyList())

        override fun observeLexemeCounts(languages: List<String>): Flow<List<LexemeCountByLanguage>> =
            flowOf(emptyList())

        override fun observeDueCounts(
            languages: List<String>,
            now: Long,
        ): Flow<List<LexemeCountByLanguage>> = flowOf(emptyList())

        override fun observeNewCounts(languages: List<String>): Flow<List<LexemeCountByLanguage>> =
            flowOf(emptyList())

        override fun observeLexemeEntries(languages: List<String>, now: Long): Flow<List<ReviewLexemeEntry>> =
            flowOf(emptyList())

        override suspend fun occurrenceSpanRowsForVersionQuery(
            trackId: Long,
            versionUuid: String,
        ): List<OccurrenceSpanRow> {
            val lexemesById = lexemeRows.associateBy { it.lexemeId }
            return lines.filter { it.trackId == trackId && it.versionUuid == versionUuid }
                .sortedBy { it.lineOrder }
                .flatMap { line ->
                    occurrenceRows.filter { it.lyricLineId == line.lyricLineId }
                        .sortedWith(compareBy({ it.utf16Start }, { it.occurrenceId }))
                        .mapNotNull { occurrence ->
                            val lexeme = lexemesById[occurrence.lexemeId] ?: return@mapNotNull null
                            OccurrenceSpanRow(
                                occurrenceId = occurrence.occurrenceId,
                                lexemeId = occurrence.lexemeId,
                                lyricLineId = occurrence.lyricLineId,
                                language = occurrence.language,
                                surface = occurrence.surface,
                                utf16Start = occurrence.utf16Start,
                                utf16End = occurrence.utf16End,
                                normalizedForm = lexeme.normalizedForm,
                                reading = lexeme.reading,
                                ipa = lexeme.ipa,
                                baseMeaning = lexeme.baseMeaning,
                            )
                        }
                }
        }
    }
}
