package com.lyricautopsy.app.study

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.review.ReviewRepositoryImpl
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import java.util.UUID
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
 * Ticket 14 Room contracts over the storyboard fixture: sparse preference
 * rows (FORCE/IGNORE upsert, FOLLOW delete), effective reason, exception
 * counts in previews/committed totals/next queue, mastery/future guards,
 * preserved due dates/lookup/history, rollback and one shared choice across
 * Songs.
 */
@RunWith(AndroidJUnit4::class)
class StudyPreferenceRepositoryTest {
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
    fun followIsAbsentAndForceIgnoreUpsertWhileFollowDeletesOnlyThatRow() = runBlocking {
        val ids = database.seedAfterTheRainFixture()
        val repository = RoomStudyPreferenceRepository(database)

        assertEquals(0, count("lexeme_study_preferences"))

        val rainFollow = requireNotNull(repository.observeLexemeDetail(ids.rain, SCOPE_FIXED_NOW).first())
        assertEquals(StudyPreference.FOLLOW, rainFollow.preference)
        assertFalse(rainFollow.explanation.inScope) // rain is CET-4 only; IELTS selected
        assertFalse(rainFollow.row.isInScope)
        assertEquals(listOf("CET-4"), rainFollow.explanation.groupBadges)
        assertTrue(rainFollow.explanation.preferenceReason.contains("跟随分组"))
        assertTrue(rainFollow.explanation.preferenceReason.contains("不属于已选分组 IELTS"))

        assertEquals(
            StudyPreferenceOutcome.Saved(ids.rain, StudyPreference.FORCE),
            repository.setPreference(ids.rain, StudyPreference.FORCE),
        )
        assertEquals("FORCE", text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.rain}"))
        val rainForced = requireNotNull(repository.observeLexemeDetail(ids.rain, SCOPE_FIXED_NOW).first())
        assertEquals(StudyPreference.FORCE, rainForced.preference)
        assertTrue(rainForced.explanation.inScope)
        assertTrue(rainForced.explanation.preferenceReason.contains("强制学习"))
        // rain is hidden in the fixture; hidden never changes eligibility.
        assertTrue(database.userContentDao().content(ids.rain)?.hidden == true)
        assertTrue(rainForced.row.isNewCard)
        assertFalse(rainForced.row.isDueCard)
        assertTrue(rainForced.explanation.inNextQueue)

        assertEquals(
            StudyPreferenceOutcome.Saved(ids.harbor, StudyPreference.IGNORE),
            repository.setPreference(ids.harbor, StudyPreference.IGNORE),
        )
        assertEquals(
            StudyPreferenceOutcome.Saved(ids.rain, StudyPreference.IGNORE),
            repository.setPreference(ids.rain, StudyPreference.IGNORE),
        )
        assertEquals("IGNORE", text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.rain}"))
        assertEquals("IGNORE", text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.harbor}"))
        val rainIgnored = requireNotNull(repository.observeLexemeDetail(ids.rain, SCOPE_FIXED_NOW).first())
        assertFalse(rainIgnored.explanation.inScope)
        assertTrue(rainIgnored.explanation.preferenceReason.contains("忽略"))
        assertFalse(rainIgnored.explanation.inNextQueue)

        // Returning to FOLLOW deletes only that lexeme's row.
        assertEquals(
            StudyPreferenceOutcome.Saved(ids.rain, StudyPreference.FOLLOW),
            repository.setPreference(ids.rain, StudyPreference.FOLLOW),
        )
        assertNull(text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.rain}"))
        assertEquals("IGNORE", text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.harbor}"))

        val restored = requireNotNull(repository.observeLexemeDetail(ids.rain, SCOPE_FIXED_NOW).first())
        assertEquals(StudyPreference.FOLLOW, restored.preference)
        assertFalse(restored.explanation.inScope)

        // An unknown lexeme is rejected with zero writes.
        val unknown = repository.setPreference(999_999L, StudyPreference.FORCE)
        assertTrue(unknown is StudyPreferenceOutcome.Failed)
        assertEquals(1, count("lexeme_study_preferences"))
    }

    @Test
    fun forceRainIgnoreHarborAndExplicitEmptyScopeFollowProjectionAcrossPreviewTotalsAndQueue() = runBlocking {
        val ids = database.seedAfterTheRainFixture()
        val trackId = database.seedAfterTheRainSong(ids)
        val preferences = RoomStudyPreferenceRepository(database)
        val scope = RoomLearningScopeRepository(database)
        val review = ReviewRepositoryImpl(database.lexemeDao())
        val eligibility = RoomStudyEligibilityRepository(database)

        suspend fun englishSummary() = review.observeLanguageSummaries(SCOPE_FIXED_NOW)
            .first().single { it.tag == "en" }

        suspend fun englishQueueIds() = review.observeLexemeEntries(SCOPE_FIXED_NOW)
            .first().filter { it.languageTag == "en" }.map { it.lexemeId }.toSet()

        // Baseline: IELTS only -> in scope 4, new 1, due 1, queue 2.
        val baseline = englishSummary()
        assertEquals(4, baseline.inScope)
        assertEquals(1, baseline.newCount)
        assertEquals(1, baseline.due)
        assertEquals(setOf(ids.happy, ids.harbor), englishQueueIds())
        assertEquals(4, database.studyScopeDao().savedScopeCount("en"))
        val loaded = scope.load("en")
        assertEquals(ScopeMode.SELECTED, loaded.savedMode)
        assertEquals(setOf("ielts"), loaded.savedSelectedKeys)
        assertEquals(4, loaded.savedTotal)
        assertEquals(4, scope.preview("en", ScopeMode.SELECTED, setOf("ielts")).proposedTotal)
        assertEquals(2, review.observeLexemeEntries(SCOPE_FIXED_NOW).first()
            .count { it.languageTag == "en" && (it.lexemeId == ids.happy || it.lexemeId == ids.harbor) })

        // harbor's due date is exactly the reference instant and still counts as due.
        val harborBefore = requireNotNull(database.studyScopeDao().observeLexemeScope(ids.harbor, SCOPE_FIXED_NOW).first())
        assertTrue(harborBefore.isDueCard)
        val harborStateBefore = requireNotNull(database.reviewStateDao().stateFor(ids.harbor))
        val harborOccurrencesBefore = database.lexemeDao().occurrences().count { it.lexemeId == ids.harbor }

        // Force rain: enters the preview, committed totals and next queue even though
        // rain is hidden and belongs to the unselected CET-4 group.
        assertEquals(
            StudyPreferenceOutcome.Saved(ids.rain, StudyPreference.FORCE),
            preferences.setPreference(ids.rain, StudyPreference.FORCE),
        )
        assertEquals(5, database.studyScopeDao().savedScopeCount("en"))
        assertEquals(5, scope.preview("en", ScopeMode.SELECTED, setOf("ielts")).proposedTotal)
        assertEquals(5, scope.load("en").savedTotal)
        val withForcedRain = englishSummary()
        assertEquals(5, withForcedRain.inScope)
        assertEquals(2, withForcedRain.newCount)
        assertEquals(1, withForcedRain.due)
        assertEquals(setOf(ids.happy, ids.harbor, ids.rain), englishQueueIds())
        assertEquals(
            TrackScopeSummary(totalLexemes = 8, inScopeLexemes = 5, markedLexemes = 4),
            eligibility.observeTrackScope(trackId, SCOPE_FIXED_NOW).first(),
        )

        // Ignore harbor: excluded from counts and queue, but due date, lookup,
        // listening contexts and review history survive.
        assertEquals(
            StudyPreferenceOutcome.Saved(ids.harbor, StudyPreference.IGNORE),
            preferences.setPreference(ids.harbor, StudyPreference.IGNORE),
        )
        val withIgnoredHarbor = englishSummary()
        assertEquals(4, withIgnoredHarbor.inScope)
        assertEquals(2, withIgnoredHarbor.newCount)
        assertEquals(0, withIgnoredHarbor.due)
        assertEquals(setOf(ids.happy, ids.rain), englishQueueIds())
        assertEquals(4, database.studyScopeDao().savedScopeCount("en"))
        val harborStateAfter = requireNotNull(database.reviewStateDao().stateFor(ids.harbor))
        assertEquals(harborStateBefore, harborStateAfter)
        assertEquals(SCOPE_FIXED_NOW, harborStateAfter.dueAt)
        assertNotNull(database.lexemeDao().observeHeadword(ids.harbor).first())
        assertTrue(database.lexemeDao().observeLexemeContexts(ids.harbor, "en").first().isNotEmpty())
        val harborDetail = requireNotNull(preferences.observeLexemeDetail(ids.harbor, SCOPE_FIXED_NOW).first())
        assertEquals(StudyPreference.IGNORE, harborDetail.preference)
        assertTrue(harborDetail.explanation.preferenceReason.contains("忽略"))
        assertEquals(harborOccurrencesBefore, database.lexemeDao().occurrences().count { it.lexemeId == ids.harbor })
        assertEquals(8, database.lexemeDao().occurrences().count())
        assertEquals(0, database.reviewEventDao().count())

        // Explicit empty selection: only personal FORCE cards remain. Forcing a
        // future card (fade) or an unrated mastered word (quiet) never makes
        // them due or new.
        preferences.setPreference(ids.fade, StudyPreference.FORCE)
        preferences.setPreference(ids.quiet, StudyPreference.FORCE)
        val emptyPreview = scope.preview("en", ScopeMode.SELECTED, emptySet())
        assertEquals(3, emptyPreview.proposedTotal) // rain, fade, quiet (harbor ignored)
        val applied = scope.apply(emptyPreview)
        assertTrue(applied is ScopeApplyOutcome.Applied)
        assertEquals(3, database.studyScopeDao().savedScopeCount("en"))
        val emptySummary = englishSummary()
        assertEquals(3, emptySummary.inScope)
        assertEquals(1, emptySummary.newCount) // rain only
        assertEquals(0, emptySummary.due) // fade future, quiet mastered unrated
        assertEquals(setOf(ids.rain), englishQueueIds())
        val fadeRow = requireNotNull(database.studyScopeDao().observeLexemeScope(ids.fade, SCOPE_FIXED_NOW).first())
        assertTrue(fadeRow.isInScope)
        assertFalse(fadeRow.isDueCard)
        assertFalse(fadeRow.isNewCard)
        val quietRow = requireNotNull(database.studyScopeDao().observeLexemeScope(ids.quiet, SCOPE_FIXED_NOW).first())
        assertTrue(quietRow.isInScope)
        assertFalse(quietRow.isNewCard) // mastered unrated is never new
        assertFalse(quietRow.isDueCard)
        assertEquals(0, database.studyScopeDao().observeLexemeScope(ids.quiet, SCOPE_FIXED_NOW)
            .first()!!.let { if (it.isNewCard) 1 else 0 })

        // Restore every preference to FOLLOW and the saved IELTS selection:
        // fixture totals return exactly.
        preferences.setPreference(ids.rain, StudyPreference.FOLLOW)
        preferences.setPreference(ids.fade, StudyPreference.FOLLOW)
        preferences.setPreference(ids.quiet, StudyPreference.FOLLOW)
        preferences.setPreference(ids.harbor, StudyPreference.FOLLOW)
        assertEquals(0, count("lexeme_study_preferences"))
        val ieltsAgain = scope.preview("en", ScopeMode.SELECTED, setOf("ielts"))
        assertEquals(4, ieltsAgain.proposedTotal)
        assertTrue(scope.apply(ieltsAgain) is ScopeApplyOutcome.Applied)
        val restored = englishSummary()
        assertEquals(4, restored.inScope)
        assertEquals(1, restored.newCount)
        assertEquals(1, restored.due)
        assertEquals(setOf(ids.happy, ids.harbor), englishQueueIds())
        assertEquals(4, database.studyScopeDao().savedScopeCount("en"))
        assertEquals(harborStateBefore, database.reviewStateDao().stateFor(ids.harbor))
        assertEquals(0, database.reviewEventDao().count())
    }

    @Test
    fun masteredDueCardStillReviewsWithinScopeAndForcedMasteredUnratedWordIsNeverNew() = runBlocking {
        val ids = database.seedAfterTheRainFixture()
        val preferences = RoomStudyPreferenceRepository(database)
        val userContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
        val review = ReviewRepositoryImpl(database.lexemeDao())

        // harbor is due exactly at the reference instant; mark it mastered.
        userContent.setFamiliarity(ids.harbor, Familiarity.KNOWN)
        val harborDetail = requireNotNull(preferences.observeLexemeDetail(ids.harbor, SCOPE_FIXED_NOW).first())
        assertTrue(harborDetail.row.isDueCard)
        assertFalse(harborDetail.row.isMarked)
        assertTrue(harborDetail.explanation.inScope)
        assertTrue(harborDetail.explanation.inNextQueue)
        assertTrue(harborDetail.explanation.masteryReason.contains("已掌握"))
        assertTrue(harborDetail.explanation.masteryReason.contains("已到期的复习仍会进入复习队列"))

        val summary = review.observeLanguageSummaries(SCOPE_FIXED_NOW).first().single { it.tag == "en" }
        assertEquals(4, summary.inScope) // mastered still counts in scope
        assertEquals(1, summary.newCount) // happy only
        assertEquals(1, summary.due) // mastered due card still due
        val queue = review.observeLexemeEntries(SCOPE_FIXED_NOW).first()
            .filter { it.languageTag == "en" }.map { it.lexemeId }.toSet()
        assertEquals(setOf(ids.happy, ids.harbor), queue)

        // Force quiet (mastered, never reviewed): included, but never new/due.
        preferences.setPreference(ids.quiet, StudyPreference.FORCE)
        val quietDetail = requireNotNull(preferences.observeLexemeDetail(ids.quiet, SCOPE_FIXED_NOW).first())
        assertTrue(quietDetail.explanation.inScope)
        assertFalse(quietDetail.row.isNewCard)
        assertFalse(quietDetail.row.isDueCard)
        assertFalse(quietDetail.explanation.inNextQueue)
        val afterForceQuiet = review.observeLanguageSummaries(SCOPE_FIXED_NOW).first().single { it.tag == "en" }
        assertEquals(4, afterForceQuiet.inScope) // quiet was already in scope via IELTS
        assertEquals(1, afterForceQuiet.newCount)
        assertEquals(1, afterForceQuiet.due)
        assertEquals(
            setOf(ids.happy, ids.harbor),
            review.observeLexemeEntries(SCOPE_FIXED_NOW).first()
                .filter { it.languageTag == "en" }.map { it.lexemeId }.toSet(),
        )
    }

    @Test
    fun preferenceAndFamiliarityEditsNeverRecordRatingsTouchReviewsVisibilityOrOtherControls() = runBlocking {
        val ids = database.seedAfterTheRainFixture()
        database.seedAfterTheRainSong(ids)
        val preferences = RoomStudyPreferenceRepository(database)
        val userContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())

        // Pre-existing learner data beside the source rows.
        userContent.setNote(ids.rain, "保留的笔记")
        userContent.addTag(ids.rain, "chorus")
        userContent.setOverride(ids.rain, UserOverrideField.MEANING, "久久不散")
        userContent.setFamiliarity(ids.light, Familiarity.LEARNING)

        val statesBefore = database.reviewStateDao().states()
        val eventsBefore = database.reviewEventDao().events()
        val contentsBefore = database.userContentDao().contents()
        val occurrencesBefore = database.lexemeDao().occurrences()
        val languageStateBefore = text("SELECT scopeMode FROM vocabulary_language_state WHERE language = 'en'")
        val selectionBefore = scalar(
            "SELECT group_concat(groupKey || ':' || selected, ',') FROM " +
                "(SELECT groupKey, selected FROM vocabulary_groups WHERE language = 'en' ORDER BY groupKey)",
        )

        // 1. Preference writes touch lexeme_study_preferences only.
        preferences.setPreference(ids.rain, StudyPreference.FORCE)
        preferences.setPreference(ids.harbor, StudyPreference.IGNORE)
        preferences.setPreference(ids.light, StudyPreference.IGNORE)
        preferences.setPreference(ids.light, StudyPreference.FOLLOW)
        assertEquals(statesBefore, database.reviewStateDao().states())
        assertEquals(eventsBefore, database.reviewEventDao().events())
        assertEquals(0, database.reviewEventDao().count())
        assertEquals(contentsBefore, database.userContentDao().contents())
        assertEquals(occurrencesBefore, database.lexemeDao().occurrences())
        assertEquals(languageStateBefore, text("SELECT scopeMode FROM vocabulary_language_state WHERE language = 'en'"))
        assertEquals(selectionBefore, scalar(
            "SELECT group_concat(groupKey || ':' || selected, ',') FROM " +
                "(SELECT groupKey, selected FROM vocabulary_groups WHERE language = 'en' ORDER BY groupKey)",
        ))
        // rain remains hidden and unrated; its due date stays null.
        val rainContent = requireNotNull(database.userContentDao().content(ids.rain))
        assertTrue(rainContent.hidden)
        assertEquals(Familiarity.UNKNOWN.storageKey, rainContent.familiarity)
        assertEquals("保留的笔记", rainContent.note)
        assertEquals(listOf("chorus"), userContent.observeTags(ids.rain).first())
        assertEquals("久久不散", userContent.observeOverride(ids.rain, UserOverrideField.MEANING).first())
        assertNull(database.reviewStateDao().stateFor(ids.rain))

        // 2. Familiarity write changes only familiarity: preference, hidden,
        // due date, history and other controls stay put.
        val preferencesBefore = listOf(
            text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.rain}"),
            text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.harbor}"),
        )
        userContent.setFamiliarity(ids.rain, Familiarity.KNOWN)
        val rainAfterFamiliarity = requireNotNull(database.userContentDao().content(ids.rain))
        assertEquals(Familiarity.KNOWN.storageKey, rainAfterFamiliarity.familiarity)
        assertTrue(rainAfterFamiliarity.hidden)
        assertEquals("保留的笔记", rainAfterFamiliarity.note)
        assertEquals(preferencesBefore, listOf(
            text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.rain}"),
            text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.harbor}"),
        ))
        assertEquals(statesBefore, database.reviewStateDao().states())
        assertEquals(eventsBefore, database.reviewEventDao().events())
        assertEquals(0, database.reviewEventDao().count())
        assertNull(database.reviewStateDao().stateFor(ids.rain))
        assertEquals(listOf("chorus"), userContent.observeTags(ids.rain).first())
        assertEquals("久久不散", userContent.observeOverride(ids.rain, UserOverrideField.MEANING).first())
        // harbor's history row is untouched.
        assertEquals(
            statesBefore.single { it.lexemeId == ids.harbor },
            database.reviewStateDao().stateFor(ids.harbor),
        )

        // 3. Hidden toggle changes only hidden.
        userContent.setHidden(ids.rain, false)
        val rainAfterHidden = requireNotNull(database.userContentDao().content(ids.rain))
        assertFalse(rainAfterHidden.hidden)
        assertEquals(Familiarity.KNOWN.storageKey, rainAfterHidden.familiarity)
        assertEquals(preferencesBefore, listOf(
            text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.rain}"),
            text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.harbor}"),
        ))
        assertEquals(statesBefore, database.reviewStateDao().states())
        assertEquals(0, database.reviewEventDao().count())

        // Detail explanation refreshes immediately after a preference write.
        preferences.setPreference(ids.rain, StudyPreference.FORCE)
        val detail = requireNotNull(preferences.observeLexemeDetail(ids.rain, SCOPE_FIXED_NOW).first())
        assertTrue(detail.explanation.inScope)
        assertTrue(detail.explanation.preferenceReason.contains("强制学习"))
        assertTrue(detail.explanation.masteryReason.contains("已掌握"))
        assertTrue(detail.explanation.masteryReason.contains("不会作为新词"))
    }

    @Test
    fun failedPreferenceWriteRollsBackWithNoPartialState() = runBlocking {
        val ids = database.seedAfterTheRainFixture()
        val healthy = RoomStudyPreferenceRepository(database)
        healthy.setPreference(ids.harbor, StudyPreference.IGNORE)

        val failing = RoomStudyPreferenceRepository(database) { error("disk full") }
        val insertOutcome = failing.setPreference(ids.rain, StudyPreference.FORCE)
        assertTrue(insertOutcome is StudyPreferenceOutcome.Failed)
        assertTrue((insertOutcome as StudyPreferenceOutcome.Failed).reason.contains("未写入"))
        assertNull(text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.rain}"))
        assertEquals("IGNORE", text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.harbor}"))

        val updateOutcome = failing.setPreference(ids.harbor, StudyPreference.FORCE)
        assertTrue(updateOutcome is StudyPreferenceOutcome.Failed)
        assertEquals("IGNORE", text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.harbor}"))

        val deleteOutcome = failing.setPreference(ids.harbor, StudyPreference.FOLLOW)
        assertTrue(deleteOutcome is StudyPreferenceOutcome.Failed)
        assertEquals("IGNORE", text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.harbor}"))
        assertEquals(1, count("lexeme_study_preferences"))
    }

    @Test
    fun storedChoiceSurvivesDatabaseReopen() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "study-preference-${UUID.randomUUID()}.db"
        var fileDatabase: LyricAutopsyDatabase? = null
        try {
            fileDatabase = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
                .allowMainThreadQueries()
                .build()
            val ids = fileDatabase.seedAfterTheRainFixture()
            val outcome = RoomStudyPreferenceRepository(fileDatabase)
                .setPreference(ids.rain, StudyPreference.FORCE)
            assertTrue(outcome is StudyPreferenceOutcome.Saved)
            val rainId = ids.rain
            fileDatabase.close()

            fileDatabase = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
                .allowMainThreadQueries()
                .build()
            val reopenedDetail = requireNotNull(
                RoomStudyPreferenceRepository(fileDatabase)
                    .observeLexemeDetail(rainId, SCOPE_FIXED_NOW).first(),
            )
            assertEquals(StudyPreference.FORCE, reopenedDetail.preference)
            assertTrue(reopenedDetail.explanation.inScope)
        } finally {
            fileDatabase?.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun sameLexemeAcrossTwoSongsKeepsOnePreferenceAndOneHistory() = runBlocking {
        val ids = database.seedAfterTheRainFixture()
        val firstSong = database.seedAfterTheRainSong(ids)
        val secondSong = database.seedCompanionSong(ids.rain, ids.harbor)
        val preferences = RoomStudyPreferenceRepository(database)
        val eligibility = RoomStudyEligibilityRepository(database)

        // One lexeme row and one due-date/history row shared by both Songs.
        assertEquals(1, count("lexemes WHERE normalizedForm = 'rain' AND language = 'en'"))
        assertEquals(2, database.lexemeDao().occurrences().count { it.lexemeId == ids.rain })
        val harborStateBefore = requireNotNull(database.reviewStateDao().stateFor(ids.harbor))

        assertEquals(
            TrackScopeSummary(totalLexemes = 8, inScopeLexemes = 4, markedLexemes = 3),
            eligibility.observeTrackScope(firstSong, SCOPE_FIXED_NOW).first(),
        )
        assertEquals(
            TrackScopeSummary(totalLexemes = 2, inScopeLexemes = 1, markedLexemes = 1),
            eligibility.observeTrackScope(secondSong, SCOPE_FIXED_NOW).first(),
        )

        preferences.setPreference(ids.rain, StudyPreference.FORCE)
        assertEquals(1, count("lexeme_study_preferences WHERE lexemeId = ${ids.rain}"))
        // The same preference changes eligibility in both Songs.
        assertEquals(
            TrackScopeSummary(totalLexemes = 8, inScopeLexemes = 5, markedLexemes = 4),
            eligibility.observeTrackScope(firstSong, SCOPE_FIXED_NOW).first(),
        )
        assertEquals(
            TrackScopeSummary(totalLexemes = 2, inScopeLexemes = 2, markedLexemes = 2),
            eligibility.observeTrackScope(secondSong, SCOPE_FIXED_NOW).first(),
        )
        preferences.setPreference(ids.harbor, StudyPreference.IGNORE)
        assertEquals(
            TrackScopeSummary(totalLexemes = 2, inScopeLexemes = 1, markedLexemes = 1),
            eligibility.observeTrackScope(secondSong, SCOPE_FIXED_NOW).first(),
        )
        assertEquals(harborStateBefore, database.reviewStateDao().stateFor(ids.harbor))

        // Re-opening the detail for the same lexeme (as from another Song)
        // shows the same single stored choice and reason.
        val detail = requireNotNull(preferences.observeLexemeDetail(ids.rain, SCOPE_FIXED_NOW).first())
        assertEquals(StudyPreference.FORCE, detail.preference)
        assertTrue(detail.explanation.preferenceReason.contains("强制学习"))
        assertEquals(
            "FORCE",
            text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.rain}"),
        )
    }

    private suspend fun LyricAutopsyDatabase.seedCompanionSong(
        rainId: Long,
        harborId: Long,
    ): Long {
        val trackDao = trackDao()
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "fixture-companion-${UUID.randomUUID()}",
                title = "Companion Song",
                artist = "Fixture",
                durationMs = 10_000L,
                primaryLanguage = "en",
                sourceFingerprint = "fixture-companion-${UUID.randomUUID()}",
                createdAt = SCOPE_FIXED_NOW,
            ),
        )
        val lineText = "rain harbor"
        trackDao.insertLyricLines(
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 1,
                    rawStartTimeMs = 0L,
                    rawEndTimeMs = 5_000L,
                    rawLineNumber = 1,
                    rawText = lineText,
                    startTimeMs = 0L,
                    endTimeMs = 5_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = lineText,
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                ),
            ),
        )
        val versionUuid = requireNotNull(trackDao.activeVersionUuidFor(trackId))
        val line = lexemeDao().lyricLinesForVersion(trackId, versionUuid).single()
        lexemeDao().insertOccurrences(
            listOf("rain" to rainId, "harbor" to harborId).map { (surface, id) ->
                val start = line.normalizedText.indexOf(surface)
                OccurrenceEntity(
                    lexemeId = id,
                    lyricLineId = line.lyricLineId,
                    language = "en",
                    surface = surface,
                    utf16Start = start,
                    utf16End = start + surface.length,
                    contextualMeaning = null,
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = SCOPE_FIXED_NOW,
                )
            },
        )
        return trackId
    }

    private fun count(tableWithWhere: String): Int =
        scalar("SELECT COUNT(*) FROM $tableWithWhere")?.toIntOrNull() ?: -1

    private fun text(sql: String): String? = scalar(sql)

    private fun scalar(sql: String): String? =
        database.openHelper.readableDatabase.query(sql).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }
}
