package com.lyricautopsy.app.study

import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.UserLexemeContentEntity
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularyGroupEntity
import com.lyricautopsy.app.data.VocabularyMembershipEntity
import java.util.UUID

/** Fixed reference instant for all Ticket 13 count/queue comparisons. */
const val SCOPE_FIXED_NOW = 1_700_000_000_000L

data class AfterTheRainIds(
    val happy: Long,
    val harbor: Long,
    val fade: Long,
    val quiet: Long,
    val rain: Long,
    val light: Long,
    val dream: Long,
    val silver: Long,
    val yoru: Long,
    val sora: Long,
    val kokoro: Long,
)

/**
 * The Storyboard acceptance fixture as explicit learning records:
 *
 * - English: IELTS {happy new, harbor due at the reference instant, fade future,
 *   quiet unrated mastered}; CET-4 {happy, rain hidden new, light new, dream new};
 *   CET-6 {harbor, silver new}; imported headwords with no learning record
 *   (habit/half/haven) never contribute.
 * - Japanese: N5 {夜 new, 空 new}; N4 {心 due}; 心臓 belongs to N2 and is
 *   dictionary-only, so it has no learning record.
 */
suspend fun LyricAutopsyDatabase.seedAfterTheRainFixture(
    now: Long = SCOPE_FIXED_NOW,
    futureOffsetMs: Long = 1L,
): AfterTheRainIds {
    suspend fun lexeme(language: String, form: String): Long {
        return lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "fixture-${UUID.randomUUID()}-$language-$form",
                language = language,
                normalizedForm = form,
                displayForm = form,
                partOfSpeech = null,
                ipa = null,
                reading = null,
                baseMeaning = null,
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = now,
            ),
        )
    }

    val ids = AfterTheRainIds(
        happy = lexeme("en", "happy"),
        harbor = lexeme("en", "harbor"),
        fade = lexeme("en", "fade"),
        quiet = lexeme("en", "quiet"),
        rain = lexeme("en", "rain"),
        light = lexeme("en", "light"),
        dream = lexeme("en", "dream"),
        silver = lexeme("en", "silver"),
        yoru = lexeme("ja", "夜"),
        sora = lexeme("ja", "空"),
        kokoro = lexeme("ja", "心"),
    )

    val vocabularyDao = vocabularyDao()
    listOf(
        VocabularyGroupEntity("en", "ielts", "IELTS", selected = true),
        VocabularyGroupEntity("en", "cet-4", "CET-4", selected = false),
        VocabularyGroupEntity("en", "cet-6", "CET-6", selected = false),
        VocabularyGroupEntity("ja", "n5", "N5", selected = true),
        VocabularyGroupEntity("ja", "n4", "N4", selected = true),
        VocabularyGroupEntity("ja", "n2", "N2", selected = false),
    ).forEach { vocabularyDao.insertGroup(it) }

    vocabularyMembershipDao().insertMemberships(
        listOf(
            VocabularyMembershipEntity("en", "ielts", "happy"),
            VocabularyMembershipEntity("en", "ielts", "harbor"),
            VocabularyMembershipEntity("en", "ielts", "fade"),
            VocabularyMembershipEntity("en", "ielts", "quiet"),
            VocabularyMembershipEntity("en", "cet-4", "happy"),
            VocabularyMembershipEntity("en", "cet-4", "rain"),
            VocabularyMembershipEntity("en", "cet-4", "light"),
            VocabularyMembershipEntity("en", "cet-4", "dream"),
            VocabularyMembershipEntity("en", "cet-6", "harbor"),
            VocabularyMembershipEntity("en", "cet-6", "silver"),
            VocabularyMembershipEntity("ja", "n5", "夜"),
            VocabularyMembershipEntity("ja", "n5", "空"),
            VocabularyMembershipEntity("ja", "n4", "心"),
            VocabularyMembershipEntity("ja", "n2", "心臓"),
        ),
    )

    listOf("habit", "half", "haven").forEach { form ->
        vocabularyDictionaryDao().insertEntry(VocabularyEntryEntity("en", form, form, form))
    }
    vocabularyDictionaryDao().insertEntry(VocabularyEntryEntity("ja", "心臓", "心臓", "心臓"))

    val content = userContentDao()
    content.upsertContent(
        UserLexemeContentEntity(
            lexemeId = ids.quiet,
            familiarity = Familiarity.KNOWN.storageKey,
            updatedAt = now,
        ),
    )
    content.upsertContent(
        UserLexemeContentEntity(
            lexemeId = ids.rain,
            hidden = true,
            updatedAt = now,
        ),
    )

    val states = reviewStateDao()
    states.upsertState(
        ReviewStateEntity(
            lexemeId = ids.harbor,
            lastRating = "KNOW",
            lastReviewedAt = now - 1_000,
            dueAt = now,
            reviewCount = 1,
            updatedAt = now,
        ),
    )
    states.upsertState(
        ReviewStateEntity(
            lexemeId = ids.fade,
            lastRating = "KNOW",
            lastReviewedAt = now - 1_000,
            dueAt = now + futureOffsetMs,
            reviewCount = 1,
            updatedAt = now,
        ),
    )
    states.upsertState(
        ReviewStateEntity(
            lexemeId = ids.kokoro,
            lastRating = "KNOW",
            lastReviewedAt = now - 2_000,
            dueAt = now - 1_000,
            reviewCount = 1,
            updatedAt = now,
        ),
    )

    openHelper.writableDatabase.execSQL(
        "INSERT INTO vocabulary_language_state (language, scopeMode, dictionaryRevision) VALUES ('en', 'SELECTED', 4)",
    )
    openHelper.writableDatabase.execSQL(
        "INSERT INTO vocabulary_language_state (language, scopeMode, dictionaryRevision) VALUES ('ja', 'SELECTED', 2)",
    )
    return ids
}

/**
 * Add a Song whose active version contains one Occurrence of each of the
 * fixture's 8 distinct English learning records.
 */
suspend fun LyricAutopsyDatabase.seedAfterTheRainSong(ids: AfterTheRainIds): Long {
    val trackDao = trackDao()
    val trackId = trackDao.insertTrack(
        TrackEntity(
            externalUuid = "fixture-song-${UUID.randomUUID()}",
            title = "After the Rain",
            artist = "Fixture",
            durationMs = 30_000L,
            primaryLanguage = "en",
            sourceFingerprint = "fixture-song-${UUID.randomUUID()}",
            createdAt = SCOPE_FIXED_NOW,
        ),
    )
    val lineText = "happy harbor fade quiet rain light dream silver"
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
    val forms = listOf(
        "happy" to ids.happy,
        "harbor" to ids.harbor,
        "fade" to ids.fade,
        "quiet" to ids.quiet,
        "rain" to ids.rain,
        "light" to ids.light,
        "dream" to ids.dream,
        "silver" to ids.silver,
    )
    lexemeDao().insertOccurrences(
        forms.map { (surface, lexemeId) ->
            val start = line.normalizedText.indexOf(surface)
            OccurrenceEntity(
                lexemeId = lexemeId,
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
