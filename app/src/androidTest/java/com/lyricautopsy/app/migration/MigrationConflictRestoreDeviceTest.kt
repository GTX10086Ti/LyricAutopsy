package com.lyricautopsy.app.migration

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.lexicon.OccurrenceReassignmentApplyOutcome
import com.lyricautopsy.app.lexicon.OccurrenceReassignmentPreviewOutcome
import com.lyricautopsy.app.lexicon.RoomOccurrenceReassignmentRepository
import com.lyricautopsy.app.library.LineKey
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 10 on device: restoring an older Song never silently replaces a
 * manual lyric choice or detaches the practice clip on that repetition.
 *
 * The fixture is one line with two `生` occurrences, a manual reassignment of
 * the second one and a clip on it. The portable position is resolved before
 * the assigned UUIDs are compared; the local manual link stays the default and
 * the backup link is written in place only when the learner picks it.
 */
@RunWith(AndroidJUnit4::class)
class MigrationConflictRestoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val cleanups = mutableListOf<() -> Unit>()

    @After
    fun cleanUp() {
        cleanups.asReversed().forEach { runCatching(it) }
        cleanups.clear()
    }

    @Test
    fun defaultKeepsTheLocalManualLinkAndClipAcrossRepeatedRestores() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "conflict-default-source-$suffix.db"
        val targetName = "conflict-default-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val packageBytes = exportPackage(sourceName, withClip = true)

        val target = openDatabase(targetName)
        val ids = seedLibrary(target, withClip = true)
        val reassigned = reassignSecondOccurrence(target, ids)
        val service = target.service()
        val countsBeforePreview = rowCounts(target)
        val ready = service.preview { ByteArrayInputStream(packageBytes) }
            as? MigrationImportRead.Ready ?: throw AssertionError("preview rejected")
        assertEquals("预览不写入", countsBeforePreview, rowCounts(target))
        assertFalse("普通关联冲突不应阻塞恢复", ready.preview.isBlocked)

        val assignment = ready.preview.occurrenceAssignments.single()
        assertEquals(ids.secondStart, assignment.position.utf16Start)
        assertEquals(ids.secondEnd, assignment.position.utf16End)
        assertEquals(LEXEME_B, assignment.localLexemeUuid)
        assertEquals(LEXEME_A, assignment.backupLexemeUuid)
        assertTrue("本地是手工关联", assignment.localManuallyAssigned)
        assertFalse("备份是自动关联", assignment.backupManuallyAssigned)
        assertEquals(MigrationOccurrenceChoice.KEEP_LOCAL, assignment.defaultChoice)
        assertTrue(
            ready.preview.conflicts.any {
                it.kind == MigrationImportConflictKind.OCCURRENCE_ASSIGNMENT_CONFLICT && !it.blocking
            },
        )
        // The clip keeps one link, so it is an existing record, not a conflict.
        assertTrue(
            ready.preview.conflicts.any {
                it.kind == MigrationImportConflictKind.PRACTICE_CLIP_EXISTS && !it.blocking
            },
        )
        assertTrue(
            ready.preview.conflicts.none {
                it.kind == MigrationImportConflictKind.PRACTICE_CLIP_CONTENT_CONFLICT
            },
        )
        assertTrue(
            ready.preview.conflicts.none {
                it.kind == MigrationImportConflictKind.OCCURRENCE_RANGE_COLLISION
            },
        )

        // Cancel: dropping the prepared value leaves every row untouched.
        val countsAfterCancel = rowCounts(target)
        assertEquals(countsBeforePreview, countsAfterCancel)
        assertOccurrences(target, secondLexeme = LEXEME_B, secondManual = true, secondMeaning = null)
        assertClip(target, ids, occurrenceId = reassigned)

        // Default restore keeps the local manual link.
        val first = service.confirm(
            MigrationImportPrepared(ready) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.MERGE,
        )
        assertEquals(1, first.keptLocalAssignments)
        assertEquals(0, first.adoptedBackupAssignments)
        assertOccurrences(target, secondLexeme = LEXEME_B, secondManual = true, secondMeaning = null)
        assertClip(target, ids, occurrenceId = reassigned)

        // Repeating the same restore adds nothing and keeps one link per position.
        val countsAfterFirst = rowCounts(target)
        val semanticAfterFirst = occurrenceAndClipRows(target)
        val repeatedRead = service.preview { ByteArrayInputStream(packageBytes) }
            as? MigrationImportRead.Ready ?: throw AssertionError("repeated preview rejected")
        assertEquals(1, repeatedRead.preview.occurrenceAssignments.size)
        val repeated = service.confirm(
            MigrationImportPrepared(repeatedRead) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.MERGE,
        )
        assertEquals(1, repeated.keptLocalAssignments)
        assertEquals(countsAfterFirst, rowCounts(target))
        assertEquals(semanticAfterFirst, occurrenceAndClipRows(target))
        target.close()

        val reopened = openDatabase(targetName)
        assertOccurrences(
            reopened,
            secondLexeme = LEXEME_B,
            secondManual = true,
            secondMeaning = null,
        )
        assertClip(reopened, ids, occurrenceId = reassigned)
    }

    @Test
    fun explicitBackupChoiceReassignsTheSurvivingOccurrenceAndKeepsOneLink() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "conflict-backup-source-$suffix.db"
        val targetName = "conflict-backup-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val packageBytes = exportPackage(sourceName, withClip = true)

        val target = openDatabase(targetName)
        val ids = seedLibrary(target, withClip = true)
        val secondOccurrenceId = reassignSecondOccurrence(target, ids)
        val service = target.service()
        val ready = service.preview { ByteArrayInputStream(packageBytes) }
            as? MigrationImportRead.Ready ?: throw AssertionError("preview rejected")
        val label = ready.preview.occurrenceAssignments.single().position.label()

        val result = service.confirm(
            MigrationImportPrepared(ready) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.MERGE,
            mapOf(label to MigrationOccurrenceChoice.USE_BACKUP),
        )
        assertEquals(0, result.keptLocalAssignments)
        assertEquals(1, result.adoptedBackupAssignments)

        // One occurrence survives at that position, carrying the backup link.
        assertOccurrences(
            target,
            secondLexeme = LEXEME_A,
            secondManual = false,
            secondMeaning = BACKUP_MEANING,
        )
        assertEquals(
            listOf(listOf(secondOccurrenceId.toString())),
            rows(
                target,
                "SELECT id FROM occurrences WHERE utf16Start = ? AND utf16End = ?",
                ids.secondStart.toString(),
                ids.secondEnd.toString(),
            ),
        )
        // The clip stays on that same surviving row with its playable range.
        assertClip(
            target,
            ids,
            occurrenceId = secondOccurrenceId,
            liveLexeme = LEXEME_A,
        )

        // Repeating the restore is a no-op: no duplicate link, same state.
        val countsAfterFirst = rowCounts(target)
        val semanticAfterFirst = occurrenceAndClipRows(target)
        val repeatedRead = service.preview { ByteArrayInputStream(packageBytes) }
            as? MigrationImportRead.Ready ?: throw AssertionError("repeated preview rejected")
        assertTrue(
            "采用备份后不再有冲突",
            repeatedRead.preview.occurrenceAssignments.isEmpty(),
        )
        val repeated = service.confirm(
            MigrationImportPrepared(repeatedRead) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.MERGE,
            mapOf(label to MigrationOccurrenceChoice.USE_BACKUP),
        )
        assertEquals(0, repeated.adoptedBackupAssignments)
        assertEquals(countsAfterFirst, rowCounts(target))
        assertEquals(semanticAfterFirst, occurrenceAndClipRows(target))
        target.close()

        val reopened = openDatabase(targetName)
        assertOccurrences(
            reopened,
            secondLexeme = LEXEME_A,
            secondManual = false,
            secondMeaning = BACKUP_MEANING,
        )
        assertClip(reopened, ids, occurrenceId = secondOccurrenceId, liveLexeme = LEXEME_A)
    }

    @Test
    fun missingClipIsRemappedToTheSurvivingOccurrenceBeforeItsContentsAreCompared() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "conflict-remap-source-$suffix.db"
        val targetName = "conflict-remap-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val packageBytes = exportPackage(sourceName, withClip = true)

        val target = openDatabase(targetName)
        val ids = seedLibrary(target, withClip = false)
        reassignSecondOccurrence(target, ids)
        val service = target.service()
        val ready = service.preview { ByteArrayInputStream(packageBytes) }
            as? MigrationImportRead.Ready ?: throw AssertionError("preview rejected")
        assertFalse(ready.preview.isBlocked)
        assertTrue(
            "备份片段未被当作内容冲突",
            ready.preview.conflicts.none {
                it.kind == MigrationImportConflictKind.PRACTICE_CLIP_CONTENT_CONFLICT
            },
        )
        service.confirm(
            MigrationImportPrepared(ready) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.MERGE,
        )
        // Kept local link: the clip is attached to the surviving occurrence (B).
        assertOccurrences(target, secondLexeme = LEXEME_B, secondManual = true, secondMeaning = null)
        assertEquals(
            listOf(listOf(LEXEME_B, ids.secondStart.toString())),
            rows(
                target,
                "SELECT l.externalUuid, o.utf16Start FROM practice_clips c " +
                    "JOIN occurrences o ON o.id = c.occurrenceId " +
                    "JOIN lexemes l ON l.id = o.lexemeId WHERE c.externalUuid = ?",
                CLIP,
            ),
        )
        assertClip(target, ids, occurrenceId = ids.secondOccurrenceId)
    }

    @Test
    fun legacyCollisionStaysReportedAndNeverBecomesAnOrdinaryChoice() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "conflict-legacy-source-$suffix.db"
        val targetName = "conflict-legacy-target-$suffix.db"
        val blockingName = "conflict-legacy-blocking-$suffix.db"
        trackDatabases(sourceName, targetName, blockingName)
        val packageBytes = exportPackage(sourceName, withClip = false)

        // Preserved legacy collision: the backup lexeme is among the local rows.
        val target = openDatabase(targetName)
        val ids = seedLibrary(target, withClip = false)
        target.openHelper.writableDatabase.execSQL(
            "UPDATE occurrences SET legacySpanSlot = 55 WHERE utf16Start = ? AND utf16End = ?",
            arrayOf(ids.secondStart, ids.secondEnd),
        )
        val ready = target.service().preview { ByteArrayInputStream(packageBytes) }
            as? MigrationImportRead.Ready ?: throw AssertionError("preview rejected")
        assertFalse(ready.preview.isBlocked)
        assertTrue(
            "旧版重叠记录照常报告",
            ready.preview.conflicts.any {
                it.kind == MigrationImportConflictKind.OCCURRENCE_RANGE_COLLISION
            },
        )
        assertTrue(
            "旧版位置不提供普通二选一",
            ready.preview.occurrenceAssignments.isEmpty(),
        )
        assertTrue(
            ready.preview.conflicts.none {
                it.kind == MigrationImportConflictKind.OCCURRENCE_ASSIGNMENT_CONFLICT
            },
        )
        val before = rowCounts(target)
        target.service().confirm(
            MigrationImportPrepared(ready) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.MERGE,
        )
        assertEquals("旧版记录保持原样", before, rowCounts(target))
        assertEquals(
            listOf(listOf("55", LEXEME_A)),
            rows(
                target,
                "SELECT o.legacySpanSlot, l.externalUuid FROM occurrences o " +
                    "JOIN lexemes l ON l.id = o.lexemeId WHERE o.utf16Start = ?",
                ids.secondStart.toString(),
            ),
        )
        target.close()

        // Unresolved legacy collision that excludes the backup lexeme stays blocking.
        val blocking = openDatabase(blockingName)
        val blockingIds = seedLibrary(blocking, withClip = false)
        blocking.openHelper.writableDatabase.execSQL(
            "UPDATE occurrences SET lexemeId = (SELECT id FROM lexemes WHERE externalUuid = ?) " +
                "WHERE utf16Start = ? AND utf16End = ?",
            arrayOf(LEXEME_B, blockingIds.secondStart, blockingIds.secondEnd),
        )
        blocking.openHelper.writableDatabase.execSQL(
            "INSERT INTO occurrences (lexemeId, lyricLineId, language, surface, utf16Start, " +
                "utf16End, contextualMeaning, provenance, createdAt, manuallyAssigned, " +
                "legacySpanSlot) SELECT lexemeId, lyricLineId, 'ja', '生', utf16Start, " +
                "utf16End, NULL, NULL, 12, 0, 66 FROM occurrences " +
                "WHERE utf16Start = ? AND utf16End = ? LIMIT 1",
            arrayOf(blockingIds.secondStart, blockingIds.secondEnd),
        )
        val blockingReady = blocking.service().preview { ByteArrayInputStream(packageBytes) }
            as? MigrationImportRead.Ready ?: throw AssertionError("blocking preview rejected")
        assertTrue("不含备份词条的旧版冲突必须阻塞", blockingReady.preview.isBlocked)
        assertTrue(
            blockingReady.preview.conflicts.any {
                it.kind == MigrationImportConflictKind.OCCURRENCE_RANGE_COLLISION && it.blocking
            },
        )
        assertTrue(blockingReady.preview.occurrenceAssignments.isEmpty())
        val countsBefore = rowCounts(blocking)
        var failure: Throwable? = null
        try {
            blocking.service().confirm(
                MigrationImportPrepared(
                    blockingReady.copy(
                        preview = blockingReady.preview.copy(conflicts = emptyList()),
                    ),
                ) { ByteArrayInputStream(packageBytes) },
                MigrationImportMode.MERGE,
                mapOf("legacy" to MigrationOccurrenceChoice.USE_BACKUP),
            )
        } catch (caught: Throwable) {
            failure = caught
        }
        assertTrue("旧版冲突不能借用普通二选一写入，实际 $failure", failure is IllegalStateException)
        assertEquals(countsBefore, rowCounts(blocking))
        blocking.close()
    }

    // -----------------------------------------------------------------
    // Fixture
    // -----------------------------------------------------------------

    private data class FixtureIds(
        val trackId: Long,
        val firstOccurrenceId: Long,
        val secondOccurrenceId: Long,
        val secondStart: Int,
        val secondEnd: Int,
        val lexemeBId: Long,
    )

    private suspend fun seedLibrary(
        database: LyricAutopsyDatabase,
        withClip: Boolean,
    ): FixtureIds {
        val trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = SONG,
                title = "生生",
                artist = "Fixture",
                durationMs = 60_000L,
                primaryLanguage = "ja",
                isMixedLanguage = false,
                sourceFingerprint = "fp-$SONG",
                createdAt = 1L,
            ),
        )
        database.trackDao().insertLyricLines(
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    versionUuid = SONG,
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = 2_000L,
                    rawLineNumber = 1,
                    rawText = "[00:01.00]生生",
                    startTimeMs = 1_000L,
                    endTimeMs = 2_000L,
                    timingSource = "DERIVED",
                    normalizedText = "生生",
                    language = "ja",
                    inlineTimingMs = null,
                    validityState = "VALID",
                    lineKey = LineKey.of("ja", "生生", 1),
                    translationText = null,
                    translationRow = null,
                    inlineRangesJson = null,
                ),
            ),
        )
        val line = database.lexemeDao().lyricLinesForVersion(trackId, SONG).single()
        val lexemeAId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = LEXEME_A,
                language = "ja",
                normalizedForm = "生",
                displayForm = "生",
                partOfSpeech = "noun",
                ipa = null,
                reading = "なま",
                baseMeaning = "生的",
                meaningSource = "DICTIONARY",
                createdAt = 10L,
                recognitionDefault = 1,
            ),
        )
        val lexemeBId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = LEXEME_B,
                language = "ja",
                normalizedForm = "生",
                displayForm = "生",
                partOfSpeech = "noun",
                ipa = null,
                reading = "せい",
                baseMeaning = "生命",
                meaningSource = "DICTIONARY",
                createdAt = 20L,
                recognitionDefault = null,
            ),
        )
        val occurrenceIds = database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = lexemeAId,
                    lyricLineId = line.lyricLineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = 0,
                    utf16End = 1,
                    contextualMeaning = FIRST_MEANING,
                    provenance = "DICTIONARY",
                    createdAt = 30L,
                    manuallyAssigned = false,
                ),
                OccurrenceEntity(
                    lexemeId = lexemeAId,
                    lyricLineId = line.lyricLineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = 1,
                    utf16End = 2,
                    contextualMeaning = BACKUP_MEANING,
                    provenance = "DICTIONARY",
                    createdAt = 31L,
                    manuallyAssigned = false,
                ),
            ),
        )
        if (withClip) {
            database.practiceClipDao().insert(
                PracticeClipEntity(
                    externalUuid = CLIP,
                    trackId = trackId,
                    sourceVersionUuid = SONG,
                    lyricLineId = line.lyricLineId,
                    lineKey = LineKey.of("ja", "生生", 1),
                    lineOrder = 1,
                    contextText = "生生",
                    occurrenceId = occurrenceIds[1],
                    utf16Start = 1,
                    utf16End = 2,
                    selectedText = "生",
                    name = "第二处精听",
                    startMs = 12_000L,
                    endMs = 13_000L,
                    source = "歌曲精听",
                    estimated = false,
                    createdAt = 40L,
                ),
            )
        }
        return FixtureIds(
            trackId = trackId,
            firstOccurrenceId = occurrenceIds[0],
            secondOccurrenceId = occurrenceIds[1],
            secondStart = 1,
            secondEnd = 2,
            lexemeBId = lexemeBId,
        )
    }

    /** The learner's manual choice on the second repetition, through the T08 seam. */
    private suspend fun reassignSecondOccurrence(
        database: LyricAutopsyDatabase,
        ids: FixtureIds,
    ): Long {
        val repository = RoomOccurrenceReassignmentRepository(database)
        val preview = repository.preview(ids.trackId, SONG, ids.secondOccurrenceId)
        assertTrue("reassignment preview: $preview", preview is OccurrenceReassignmentPreviewOutcome.Ready)
        val outcome = repository.apply(
            (preview as OccurrenceReassignmentPreviewOutcome.Ready).preview,
            ids.lexemeBId,
        )
        assertTrue("reassignment apply: $outcome", outcome is OccurrenceReassignmentApplyOutcome.Applied)
        return ids.secondOccurrenceId
    }

    private fun LyricAutopsyDatabase.service(): DefaultMigrationImportService =
        DefaultMigrationImportService(migrationImportDao(), InMemoryMigrationImportAudioStore())

    private fun assertOccurrences(
        database: LyricAutopsyDatabase,
        secondLexeme: String,
        secondManual: Boolean,
        secondMeaning: String?,
    ) {
        assertEquals(
            listOf(
                listOf("0", LEXEME_A, "0", FIRST_MEANING),
                listOf("1", secondLexeme, if (secondManual) "1" else "0", secondMeaning),
            ),
            rows(
                database,
                "SELECT o.utf16Start, l.externalUuid, o.manuallyAssigned, o.contextualMeaning " +
                    "FROM occurrences o JOIN lexemes l ON l.id = o.lexemeId ORDER BY o.utf16Start",
            ),
        )
    }

    private fun assertClip(
        database: LyricAutopsyDatabase,
        ids: FixtureIds,
        occurrenceId: Long,
        liveLexeme: String = LEXEME_B,
    ) {
        assertEquals(
            listOf(
                listOf(
                    occurrenceId.toString(),
                    ids.trackId.toString(),
                    "1",
                    "2",
                    "12000",
                    "13000",
                    "第二处精听",
                    liveLexeme,
                ),
            ),
            rows(
                database,
                "SELECT c.occurrenceId, c.trackId, c.utf16Start, c.utf16End, c.startMs, c.endMs, " +
                    "c.name, l.externalUuid FROM practice_clips c " +
                    "LEFT JOIN occurrences o ON o.id = c.occurrenceId " +
                    "LEFT JOIN lexemes l ON l.id = o.lexemeId WHERE c.externalUuid = ?",
                CLIP,
            ),
        )
    }

    private suspend fun exportPackage(sourceName: String, withClip: Boolean): ByteArray {
        val source = openDatabase(sourceName)
        seedLibrary(source, withClip = withClip)
        val packager = MigrationAudioPackager(
            source = RoomMigrationAudioExportSource(source.migrationAudioExportDao()),
            reader = object : MigrationAudioReader {
                override fun displayName(locator: String): String? = null
                override fun byteSize(locator: String): Long? = null
                override fun open(locator: String): java.io.InputStream? = null
            },
        )
        val assembly = MigrationPackageAssembler(
            tracks = RoomMigrationTrackExportSource(source.migrationTrackExportDao()),
            lexemes = RoomMigrationLexemeExportSource(source.migrationLexemeExportDao()),
            userContent = RoomMigrationUserContentExportSource(
                source.migrationUserContentExportDao(),
            ),
            review = RoomMigrationReviewExportSource(source.migrationReviewExportDao()),
            grammar = RoomMigrationGrammarExportSource(source.migrationGrammarExportDao()),
            audio = packager,
            appIdentity = MigrationAppIdentity("1.14.0-t10", 1_140L),
            now = { 1_700_000_000_000L },
            practiceClips = RoomMigrationPracticeClipExportSource(
                source.migrationPracticeClipExportDao(),
            ),
        ).assemble(MigrationMediaPolicy.METADATA_ONLY)
        val bytes = (assembly as? MigrationPackageAssemblyResult.Ready
            ?: throw AssertionError("export rejected: $assembly")).assembly
            .packageText.toByteArray(Charsets.UTF_8)
        source.close()
        return bytes
    }

    private fun occurrenceAndClipRows(database: LyricAutopsyDatabase): List<List<String?>> = rows(
        database,
        "SELECT o.utf16Start, l.externalUuid, o.manuallyAssigned, o.contextualMeaning, " +
            "c.externalUuid, c.startMs, c.endMs FROM occurrences o " +
            "JOIN lexemes l ON l.id = o.lexemeId " +
            "LEFT JOIN practice_clips c ON c.occurrenceId = o.id ORDER BY o.utf16Start",
    )

    private fun rowCounts(database: LyricAutopsyDatabase): Map<String, Long> {
        val db = database.openHelper.readableDatabase
        return listOf(
            "tracks", "lyric_versions", "lyric_lines", "lexemes", "occurrences",
            "practice_clips", "review_states", "review_events",
        ).associateWith { table ->
            db.query("SELECT COUNT(*) FROM $table", arrayOf<String>()).use { cursor ->
                cursor.moveToFirst()
                cursor.getLong(0)
            }
        }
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
        const val SONG = "conflict-song"
        const val LEXEME_A = "conflict-nama"
        const val LEXEME_B = "conflict-sei"
        const val CLIP = "conflict-clip"
        const val FIRST_MEANING = "这里读なま"
        const val BACKUP_MEANING = "备份第二处语境"
    }
}
