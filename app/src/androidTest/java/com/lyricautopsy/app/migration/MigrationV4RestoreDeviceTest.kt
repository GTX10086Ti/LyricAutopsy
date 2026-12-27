package com.lyricautopsy.app.migration

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.ReviewEventEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.UserLexemeContentEntity
import com.lyricautopsy.app.data.UserOverrideEntity
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularyMembershipEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.library.LineKey
import com.lyricautopsy.app.search.SearchRepositoryImpl
import com.lyricautopsy.app.search.SearchResultKind
import com.lyricautopsy.app.study.StudyPreference
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 03 device seam: two lexemes with identical language, headword and
 * reading keep independent histories across export and repeated restore; search
 * returns each identity once and editing one leaves its peer untouched; a
 * legacy v3 backup for the same spelling merges with a reported default conflict.
 */
@RunWith(AndroidJUnit4::class)
class MigrationV4RestoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val cleanups = mutableListOf<() -> Unit>()

    @After
    fun cleanUp() {
        cleanups.asReversed().forEach { runCatching(it) }
        cleanups.clear()
    }

    @Test
    fun twoSameHeadwordPeersRoundTripTwiceAndKeepIndependentHistoryAndSearchIdentity() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "v4-peer-source-$suffix.db"
        val targetName = "v4-peer-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        seedTwoPeers(source)
        val packageBytes = assemble(source).packageText.toByteArray(Charsets.UTF_8)
        source.close()

        val verified = MigrationPackageVerifier.verify { ByteArrayInputStream(packageBytes) }
            as? MigrationPackageVerification.Verified
            ?: throw AssertionError("v4 package did not verify")
        assertEquals(MIGRATION_PACKAGE_SCHEMA_VERSION, verified.packageValue.manifest.schemaVersion)
        val exported = MigrationLexemeExport.decodeSnapshot(verified.packageValue.sections)
        assertEquals(listOf(PEER_A, PEER_B), exported.lexemes.map { it.externalUuid })
        assertEquals(listOf(1, null), exported.lexemes.map { it.recognitionDefault })
        assertEquals(listOf(true, false), exported.lexemes.map { it.learnerCreated })
        assertEquals(listOf("生のまま", null), exported.lexemes.map { it.recallCue })
        assertEquals(listOf(false, true), exported.occurrences.map { it.manuallyAssigned })

        val target = openDatabase(targetName)
        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val firstRead = service.preview { ByteArrayInputStream(packageBytes) }
            as? MigrationImportRead.Ready
            ?: throw AssertionError("v4 preview was rejected")
        assertFalse(firstRead.preview.isBlocked)
        assertTrue(firstRead.preview.conflicts.isEmpty())
        val firstResult = service.confirm(
            MigrationImportPrepared(firstRead) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.MERGE,
        )
        assertEquals(2, firstResult.insertedLexemes)
        assertEquals(2, firstResult.insertedOccurrences)
        assertEquals(2, firstResult.insertedEvents)
        assertPeerState(target)

        val countsAfterFirst = rowCounts(target)
        val historiesAfterFirst = historyRows(target)
        val secondRead = service.preview { ByteArrayInputStream(packageBytes) }
            as? MigrationImportRead.Ready
            ?: throw AssertionError("repeated preview was rejected")
        assertFalse(secondRead.preview.isBlocked)
        val secondResult = service.confirm(
            MigrationImportPrepared(secondRead) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.MERGE,
        )
        assertEquals(0, secondResult.insertedLexemes)
        assertEquals(0, secondResult.insertedOccurrences)
        assertEquals(0, secondResult.insertedEvents)
        assertEquals(2, secondResult.keptLexemes)
        assertEquals(countsAfterFirst, rowCounts(target))
        assertEquals(historiesAfterFirst, historyRows(target))
        assertPeerState(target)

        // Exporting the restored library preserves both identities and histories.
        val reExport = assemble(target)
        val reExported = MigrationLexemeExport.decodeSnapshot(reExport.packageValue.sections)
        assertEquals(exported.lexemes, reExported.lexemes)
        assertEquals(exported.occurrences, reExported.occurrences)

        // Search returns each identical-looking peer once.
        val search = SearchRepositoryImpl(target.searchDao())
        val results = search.search("生").first()
        val lexemeHits = results.filter { it.kind == SearchResultKind.LEXEME && it.lexemeId != null }
        assertEquals(2, lexemeHits.size)
        assertEquals(2, lexemeHits.mapNotNull { it.lexemeId }.distinct().size)
        val peerAId = target.migrationImportDao().lexemeIdFor(PEER_A)
            ?: throw AssertionError("peer A missing")
        val peerBId = target.migrationImportDao().lexemeIdFor(PEER_B)
            ?: throw AssertionError("peer B missing")
        assertEquals(setOf(peerAId, peerBId), lexemeHits.mapNotNull { it.lexemeId }.toSet())

        // Editing one identity leaves its identical-looking peer untouched.
        val userContent = UserContentRepositoryImpl(target.userContentDao(), target.lexemeDao())
        userContent.setNote(peerAId, "只改甲")
        userContent.addTag(peerAId, "甲新标签")
        userContent.setOverride(peerAId, UserOverrideField.MEANING, "只改甲义")
        target.userContentDao().upsertContent(
            UserLexemeContentEntity(
                lexemeId = peerAId,
                note = "只改甲",
                familiarity = Familiarity.KNOWN.storageKey,
                hidden = false,
                updatedAt = 900L,
            ),
        )
        assertEquals(
            listOf(listOf("只改甲", "KNOWN", "0")),
            rows(
                target,
                "SELECT c.note, c.familiarity, c.hidden FROM user_lexeme_content c " +
                    "JOIN lexemes l ON l.id = c.lexemeId WHERE l.externalUuid = ?",
                PEER_A,
            ),
        )
        assertEquals(
            listOf(listOf("乙的笔记", "KNOWN", "1")),
            rows(
                target,
                "SELECT c.note, c.familiarity, c.hidden FROM user_lexeme_content c " +
                    "JOIN lexemes l ON l.id = c.lexemeId WHERE l.externalUuid = ?",
                PEER_B,
            ),
        )
        assertEquals(
            listOf(listOf("只改甲义")),
            rows(
                target,
                "SELECT o.value FROM user_overrides o JOIN lexemes l ON l.id = o.lexemeId " +
                    "WHERE l.externalUuid = ? AND o.field = 'MEANING'",
                PEER_A,
            ),
        )
        assertEquals(
            listOf(listOf("生命（乙）")),
            rows(
                target,
                "SELECT o.value FROM user_overrides o JOIN lexemes l ON l.id = o.lexemeId " +
                    "WHERE l.externalUuid = ? AND o.field = 'MEANING'",
                PEER_B,
            ),
        )
        assertEquals(
            listOf("甲新标签", "甲标签"),
            rows(
                target,
                "SELECT t.name FROM tags t JOIN lexeme_tags lt ON lt.tagId = t.tagId " +
                    "JOIN lexemes l ON l.id = lt.lexemeId WHERE l.externalUuid = ? ORDER BY t.name",
                PEER_A,
            ).map { it.single().orEmpty() },
        )
        assertEquals(
            listOf("乙标签"),
            rows(
                target,
                "SELECT t.name FROM tags t JOIN lexeme_tags lt ON lt.tagId = t.tagId " +
                    "JOIN lexemes l ON l.id = lt.lexemeId WHERE l.externalUuid = ? ORDER BY t.name",
                PEER_B,
            ).map { it.single().orEmpty() },
        )
        assertEquals(
            listOf(listOf("1", "FUZZY")),
            rows(
                target,
                "SELECT rs.reviewCount, rs.lastRating FROM review_states rs " +
                    "JOIN lexemes l ON l.id = rs.lexemeId WHERE l.externalUuid = ?",
                PEER_B,
            ),
        )
    }

    @Test
    fun legacyV3BackupForSameSpellingReportsDefaultConflictAndReplaceMakesBackupDefault() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "v4-legacy-source-$suffix.db"
        val mergeName = "v4-legacy-merge-$suffix.db"
        val replaceName = "v4-legacy-replace-$suffix.db"
        trackDatabases(sourceName, mergeName, replaceName)
        val source = openDatabase(sourceName)
        seedSinglePeer(source, externalUuid = "legacy-peer", note = "备份笔记")
        val legacyAssembly = asLegacyV3(assemble(source))
        val legacyBytes = legacyAssembly.packageText.toByteArray(Charsets.UTF_8)
        source.close()
        assertEquals(
            MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION,
            legacyAssembly.packageValue.manifest.schemaVersion,
        )

        val mergeTarget = openDatabase(mergeName)
        seedLocalPeer(mergeTarget)
        val mergeService = DefaultMigrationImportService(
            mergeTarget.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val mergeRead = mergeService.preview { ByteArrayInputStream(legacyBytes) }
            as? MigrationImportRead.Ready
            ?: throw AssertionError("legacy v3 preview was rejected")
        assertFalse(mergeRead.preview.isBlocked)
        val conflict = mergeRead.preview.conflicts.single {
            it.kind == MigrationImportConflictKind.RECOGNITION_DEFAULT_CONFLICT
        }
        assertFalse(conflict.blocking)
        assertEquals("legacy-peer", conflict.identity)
        assertTrue(conflict.detail.contains("local-peer"))
        val mergeResult = mergeService.confirm(
            MigrationImportPrepared(mergeRead) { ByteArrayInputStream(legacyBytes) },
            MigrationImportMode.MERGE,
        )
        assertEquals(1, mergeResult.insertedLexemes)
        assertEquals(
            listOf(listOf("legacy-peer"), listOf("local-peer")),
            rows(
                mergeTarget,
                "SELECT externalUuid FROM lexemes WHERE language = 'ja' " +
                    "AND normalizedForm = '生' ORDER BY externalUuid",
            ),
        )
        assertEquals(
            listOf(listOf("local-peer")),
            rows(
                mergeTarget,
                "SELECT externalUuid FROM lexemes WHERE language = 'ja' " +
                    "AND normalizedForm = '生' AND recognitionDefault = 1",
            ),
        )
        assertEquals(
            listOf(listOf("legacy-peer")),
            rows(
                mergeTarget,
                "SELECT externalUuid FROM lexemes WHERE externalUuid = 'legacy-peer' " +
                    "AND recognitionDefault IS NULL",
            ),
        )
        assertEquals(
            listOf(listOf("备份笔记"), listOf("本地笔记")),
            rows(
                mergeTarget,
                "SELECT c.note FROM user_lexeme_content c JOIN lexemes l ON l.id = c.lexemeId " +
                    "WHERE l.language = 'ja' AND l.normalizedForm = '生' ORDER BY c.note",
            ),
        )
        assertEquals(
            listOf(
                listOf("legacy-event", "1"),
                listOf("local-event", "2"),
                listOf("local-event-2", "2"),
            ),
            rows(
                mergeTarget,
                "SELECT e.externalUuid, rs.reviewCount FROM review_events e " +
                    "JOIN lexemes l ON l.id = e.lexemeId " +
                    "JOIN review_states rs ON rs.lexemeId = l.id " +
                    "WHERE l.language = 'ja' AND l.normalizedForm = '生' ORDER BY e.externalUuid",
            ),
        )
        assertTrue(mergeTarget.lexemeDao().recognitionDefaultViolations().isEmpty())
        assertEquals(
            "local-peer",
            mergeTarget.lexemeDao().findLexeme("ja", "生")?.externalUuid,
        )

        // REPLACE makes the backup's default authoritative while keeping one default.
        val replaceTarget = openDatabase(replaceName)
        seedLocalPeer(replaceTarget)
        val replaceService = DefaultMigrationImportService(
            replaceTarget.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val replaceRead = replaceService.preview { ByteArrayInputStream(legacyBytes) }
            as? MigrationImportRead.Ready
            ?: throw AssertionError("legacy v3 replace preview was rejected")
        assertFalse(replaceRead.preview.isBlocked)
        assertTrue(
            replaceRead.preview.conflicts.any {
                it.kind == MigrationImportConflictKind.RECOGNITION_DEFAULT_CONFLICT && !it.blocking
            },
        )
        replaceService.confirm(
            MigrationImportPrepared(replaceRead) { ByteArrayInputStream(legacyBytes) },
            MigrationImportMode.REPLACE,
        )
        assertEquals(
            listOf(listOf("legacy-peer")),
            rows(
                replaceTarget,
                "SELECT externalUuid FROM lexemes WHERE language = 'ja' " +
                    "AND normalizedForm = '生' AND recognitionDefault = 1",
            ),
        )
        assertEquals(
            listOf(listOf("local-peer")),
            rows(
                replaceTarget,
                "SELECT externalUuid FROM lexemes WHERE externalUuid = 'local-peer' " +
                    "AND recognitionDefault IS NULL",
            ),
        )
        assertTrue(replaceTarget.lexemeDao().recognitionDefaultViolations().isEmpty())
        assertEquals(
            "legacy-peer",
            replaceTarget.lexemeDao().findLexeme("ja", "生")?.externalUuid,
        )
        assertEquals(
            listOf(listOf("备份笔记"), listOf("本地笔记")),
            rows(
                replaceTarget,
                "SELECT c.note FROM user_lexeme_content c JOIN lexemes l ON l.id = c.lexemeId " +
                    "WHERE l.language = 'ja' AND l.normalizedForm = '生' ORDER BY c.note",
            ),
        )
    }

    // -----------------------------------------------------------------
    // Seeding and verification helpers
    // -----------------------------------------------------------------

    private suspend fun seedTwoPeers(database: LyricAutopsyDatabase) {
        val trackId = seedTrackAndLine(database, text = "生生")
        val line = database.lexemeDao().lyricLinesForVersion(trackId, TRACK).single()
        val lexemeDao = database.lexemeDao()
        val peerAId = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = PEER_A,
                language = "ja",
                normalizedForm = "生",
                displayForm = "生",
                partOfSpeech = "noun",
                ipa = null,
                reading = "なま",
                baseMeaning = "生的",
                meaningSource = "DICTIONARY",
                createdAt = 10L,
                learnerCreated = true,
                recallCue = "生のまま",
                recognitionDefault = 1,
            ),
        )
        val peerBId = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = PEER_B,
                language = "ja",
                normalizedForm = "生",
                displayForm = "生",
                partOfSpeech = "noun",
                ipa = null,
                reading = "なま",
                baseMeaning = "生命",
                meaningSource = "DICTIONARY",
                createdAt = 20L,
                learnerCreated = false,
                recallCue = null,
                recognitionDefault = null,
            ),
        )
        lexemeDao.insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = peerAId,
                    lyricLineId = line.lyricLineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = 0,
                    utf16End = 1,
                    contextualMeaning = "甲上下文",
                    provenance = "DICTIONARY",
                    createdAt = 30L,
                    manuallyAssigned = false,
                ),
                OccurrenceEntity(
                    lexemeId = peerBId,
                    lyricLineId = line.lyricLineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = 1,
                    utf16End = 2,
                    contextualMeaning = "乙上下文",
                    provenance = "DICTIONARY",
                    createdAt = 31L,
                    manuallyAssigned = true,
                ),
            ),
        )
        database.reviewRecordingDao().record(
            ReviewEventEntity(
                externalUuid = "event-a",
                lexemeId = peerAId,
                initialRating = "FUZZY",
                finalRating = "KNOW",
                wasRerated = true,
                detailOpened = true,
                occurredAt = 90L,
                responseTimeMs = 500L,
                schedulerVersion = "v1",
            ),
            ReviewStateEntity(
                lexemeId = peerAId,
                lastRating = "KNOW",
                lastReviewedAt = 100L,
                dueAt = 200L,
                reviewCount = 0,
                updatedAt = 100L,
            ),
        )
        database.reviewRecordingDao().record(
            ReviewEventEntity(
                externalUuid = "event-b",
                lexemeId = peerBId,
                initialRating = "FORGET",
                finalRating = "FUZZY",
                wasRerated = false,
                detailOpened = false,
                occurredAt = 95L,
                responseTimeMs = null,
                schedulerVersion = "v1",
            ),
            ReviewStateEntity(
                lexemeId = peerBId,
                lastRating = "FUZZY",
                lastReviewedAt = 110L,
                dueAt = 210L,
                reviewCount = 0,
                updatedAt = 110L,
            ),
        )
        val content = database.userContentDao()
        content.upsertContent(
            UserLexemeContentEntity(
                lexemeId = peerAId,
                note = "甲的笔记",
                familiarity = Familiarity.LEARNING.storageKey,
                hidden = false,
                updatedAt = 120L,
            ),
        )
        content.upsertContent(
            UserLexemeContentEntity(
                lexemeId = peerBId,
                note = "乙的笔记",
                familiarity = Familiarity.KNOWN.storageKey,
                hidden = true,
                updatedAt = 130L,
            ),
        )
        content.attachTag(peerAId, "甲标签", 140L)
        content.attachTag(peerBId, "乙标签", 141L)
        content.upsertOverride(
            UserOverrideEntity(
                lexemeId = peerAId,
                field = UserOverrideField.MEANING.storageKey,
                value = "生的（甲）",
                updatedAt = 150L,
            ),
        )
        content.upsertOverride(
            UserOverrideEntity(
                lexemeId = peerBId,
                field = UserOverrideField.MEANING.storageKey,
                value = "生命（乙）",
                updatedAt = 160L,
            ),
        )
        val scope = database.studyScopeDao()
        scope.upsertPreference(peerAId, StudyPreference.FORCE.storageKey)
        scope.upsertPreference(peerBId, StudyPreference.IGNORE.storageKey)
        scope.insertGroupIfAbsent("ja", "n5", "N5")
        database.vocabularyMembershipDao().insertMemberships(
            listOf(VocabularyMembershipEntity("ja", "n5", "生")),
        )
        val dictionary = database.vocabularyDictionaryDao()
        dictionary.insertEntry(VocabularyEntryEntity("ja", "生", "生", "せい"))
        dictionary.insertSenses(
            listOf(VocabularySenseEntity("ja", "生", 0, "noun", "生命", null, "せい")),
        )
    }

    private suspend fun seedSinglePeer(
        database: LyricAutopsyDatabase,
        externalUuid: String,
        note: String,
    ) {
        val peerId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = externalUuid,
                language = "ja",
                normalizedForm = "生",
                displayForm = "生",
                partOfSpeech = "noun",
                ipa = null,
                reading = "なま",
                baseMeaning = "生命",
                meaningSource = "DICTIONARY",
                createdAt = 20L,
                learnerCreated = false,
                recallCue = null,
                recognitionDefault = 1,
            ),
        )
        database.reviewRecordingDao().record(
            ReviewEventEntity(
                externalUuid = "legacy-event",
                lexemeId = peerId,
                initialRating = "FORGET",
                finalRating = "FUZZY",
                wasRerated = false,
                detailOpened = false,
                occurredAt = 95L,
                responseTimeMs = null,
                schedulerVersion = "v1",
            ),
            ReviewStateEntity(
                lexemeId = peerId,
                lastRating = "FUZZY",
                lastReviewedAt = 110L,
                dueAt = 210L,
                reviewCount = 0,
                updatedAt = 110L,
            ),
        )
        database.userContentDao().upsertContent(
            UserLexemeContentEntity(
                lexemeId = peerId,
                note = note,
                familiarity = Familiarity.LEARNING.storageKey,
                hidden = false,
                updatedAt = 130L,
            ),
        )
    }

    private suspend fun seedLocalPeer(database: LyricAutopsyDatabase) {
        val localId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "local-peer",
                language = "ja",
                normalizedForm = "生",
                displayForm = "生",
                partOfSpeech = "noun",
                ipa = null,
                reading = "なま",
                baseMeaning = "本地生命",
                meaningSource = "DICTIONARY",
                createdAt = 5L,
                learnerCreated = false,
                recallCue = "本地提示",
                recognitionDefault = 1,
            ),
        )
        database.reviewRecordingDao().record(
            ReviewEventEntity(
                externalUuid = "local-event",
                lexemeId = localId,
                initialRating = "FUZZY",
                finalRating = "KNOW",
                wasRerated = true,
                detailOpened = true,
                occurredAt = 50L,
                responseTimeMs = 700L,
                schedulerVersion = "v1",
            ),
            ReviewStateEntity(
                lexemeId = localId,
                lastRating = "KNOW",
                lastReviewedAt = 60L,
                dueAt = 160L,
                reviewCount = 0,
                updatedAt = 60L,
            ),
        )
        database.reviewRecordingDao().record(
            ReviewEventEntity(
                externalUuid = "local-event-2",
                lexemeId = localId,
                initialRating = "KNOW",
                finalRating = "KNOW",
                wasRerated = false,
                detailOpened = false,
                occurredAt = 70L,
                responseTimeMs = 300L,
                schedulerVersion = "v1",
            ),
            ReviewStateEntity(
                lexemeId = localId,
                lastRating = "KNOW",
                lastReviewedAt = 80L,
                dueAt = 180L,
                reviewCount = 0,
                updatedAt = 80L,
            ),
        )
        database.userContentDao().upsertContent(
            UserLexemeContentEntity(
                lexemeId = localId,
                note = "本地笔记",
                familiarity = Familiarity.LEARNING.storageKey,
                hidden = false,
                updatedAt = 70L,
            ),
        )
    }

    private suspend fun seedTrackAndLine(database: LyricAutopsyDatabase, text: String): Long {
        val trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = TRACK,
                title = "同形词条",
                artist = "Fixture",
                durationMs = 60_000L,
                primaryLanguage = "ja",
                isMixedLanguage = false,
                sourceFingerprint = "fp-$TRACK",
                createdAt = 1L,
            ),
        )
        database.trackDao().insertLyricLines(
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    versionUuid = TRACK,
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = 3_000L,
                    rawLineNumber = 1,
                    rawText = "[00:01.00]$text",
                    startTimeMs = 1_000L,
                    endTimeMs = 3_000L,
                    timingSource = "DERIVED",
                    normalizedText = text,
                    language = "ja",
                    inlineTimingMs = null,
                    validityState = "VALID",
                    lineKey = LineKey.of("ja", text, 1),
                    translationText = null,
                    translationRow = null,
                    inlineRangesJson = null,
                ),
            ),
        )
        return trackId
    }

    private suspend fun assertPeerState(database: LyricAutopsyDatabase) {
        assertEquals(
            listOf(
                listOf("peer-a", "1", "1", "生のまま"),
                listOf("peer-b", "0", null, null),
            ),
            rows(
                database,
                "SELECT externalUuid, learnerCreated, recognitionDefault, recallCue " +
                    "FROM lexemes ORDER BY externalUuid",
            ),
        )
        assertEquals(
            listOf(
                listOf("peer-a", "0", "1", "0", "甲上下文"),
                listOf("peer-b", "1", "2", "1", "乙上下文"),
            ),
            rows(
                database,
                "SELECT l.externalUuid, o.utf16Start, o.utf16End, o.manuallyAssigned, " +
                    "o.contextualMeaning FROM occurrences o JOIN lexemes l ON l.id = o.lexemeId " +
                    "ORDER BY o.utf16Start",
            ),
        )
        assertEquals(
            listOf(
                listOf("peer-a", "KNOW", "200", "1"),
                listOf("peer-b", "FUZZY", "210", "1"),
            ),
            rows(
                database,
                "SELECT l.externalUuid, rs.lastRating, rs.dueAt, rs.reviewCount " +
                    "FROM review_states rs JOIN lexemes l ON l.id = rs.lexemeId " +
                    "ORDER BY l.externalUuid",
            ),
        )
        assertEquals(
            listOf(
                listOf("event-a", "peer-a", "FUZZY", "KNOW", "1", "1"),
                listOf("event-b", "peer-b", "FORGET", "FUZZY", "0", "0"),
            ),
            rows(
                database,
                "SELECT e.externalUuid, l.externalUuid, e.initialRating, e.finalRating, " +
                    "e.wasRerated, e.detailOpened FROM review_events e " +
                    "JOIN lexemes l ON l.id = e.lexemeId ORDER BY e.externalUuid",
            ),
        )
        assertEquals(
            listOf(
                listOf("peer-a", "甲的笔记", "LEARNING", "0"),
                listOf("peer-b", "乙的笔记", "KNOWN", "1"),
            ),
            rows(
                database,
                "SELECT l.externalUuid, c.note, c.familiarity, c.hidden FROM user_lexeme_content c " +
                    "JOIN lexemes l ON l.id = c.lexemeId ORDER BY l.externalUuid",
            ),
        )
        assertEquals(
            listOf(
                listOf("peer-a", "FORCE"),
                listOf("peer-b", "IGNORE"),
            ),
            rows(
                database,
                "SELECT l.externalUuid, p.preference FROM lexeme_study_preferences p " +
                    "JOIN lexemes l ON l.id = p.lexemeId ORDER BY l.externalUuid",
            ),
        )
        assertTrue(database.lexemeDao().recognitionDefaultViolations().isEmpty())
        assertEquals(
            "peer-a",
            database.lexemeDao().findLexeme("ja", "生")?.externalUuid,
        )
        assertEquals(
            listOf(listOf("peer-a")),
            rows(
                database,
                "SELECT externalUuid FROM lexemes WHERE language = 'ja' " +
                    "AND normalizedForm = '生' AND recognitionDefault = 1",
            ),
        )
    }

    private fun historyRows(database: LyricAutopsyDatabase): List<List<String?>> = rows(
        database,
        "SELECT l.externalUuid, rs.lastRating, rs.lastReviewedAt, rs.dueAt, rs.reviewCount, " +
            "rs.updatedAt, e.externalUuid, e.initialRating, e.finalRating FROM review_states rs " +
            "JOIN lexemes l ON l.id = rs.lexemeId JOIN review_events e ON e.lexemeId = l.id " +
            "ORDER BY l.externalUuid, e.externalUuid",
    )

    private fun rowCounts(database: LyricAutopsyDatabase): Map<String, Long> {
        val db = database.openHelper.readableDatabase
        return listOf(
            "tracks", "lyric_versions", "lyric_lines", "lexemes", "occurrences",
            "review_states", "review_events", "user_lexeme_content", "tags",
            "lexeme_tags", "user_overrides", "lexeme_study_preferences",
            "vocabulary_groups", "vocabulary_memberships", "vocabulary_entries",
            "vocabulary_senses", "vocabulary_language_state",
        ).associateWith { table ->
            db.query("SELECT COUNT(*) FROM $table", arrayOf<String>()).use { cursor ->
                cursor.moveToFirst()
                cursor.getLong(0)
            }
        }
    }

    private suspend fun assemble(database: LyricAutopsyDatabase): MigrationPackageAssembly {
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
            appIdentity = MigrationAppIdentity("1.14.0-v4-device", 1_140L),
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

    private fun asLegacyV3(assembly: MigrationPackageAssembly): MigrationPackageAssembly {
        val sections = LinkedHashMap<String, String>()
        MigrationSections.ALL_V3.forEach { section ->
            sections[section] = assembly.packageValue.sections.getValue(section)
        }
        val summary = MigrationDataSummary.fromSections(
            sections,
            MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION,
        ) ?: throw AssertionError("v3 sections are not arrays")
        val packageValue = MigrationPackage(
            manifest = assembly.packageValue.manifest.copy(
                schemaVersion = MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION,
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary,
            ),
            sections = sections,
        )
        val text = (MigrationManifestCodec.encode(packageValue) as MigrationPackageEncode.Valid).text
        return MigrationPackageAssembly(text, packageValue, assembly.audio)
    }

    private fun rows(
        database: LyricAutopsyDatabase,
        sql: String,
        vararg args: String,
    ): List<List<String?>> {
        val db = database.openHelper.readableDatabase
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
        const val TRACK = "v4-peer-track"
        const val PEER_A = "peer-a"
        const val PEER_B = "peer-b"
    }
}
