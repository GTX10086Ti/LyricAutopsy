package com.lyricautopsy.app.migration

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.GrammarPackEntity
import com.lyricautopsy.app.data.GrammarPackLineEntity
import com.lyricautopsy.app.data.GrammarPackPointEntity
import com.lyricautopsy.app.data.HiddenGrammarPointEntity
import com.lyricautopsy.app.data.LanguagePackEntity
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricVersionEntity
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TagEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLyricStateEntity
import com.lyricautopsy.app.data.LyricVersionActivationResult
import com.lyricautopsy.app.data.UserLexemeContentEntity
import com.lyricautopsy.app.data.UserOverrideEntity
import com.lyricautopsy.app.data.grammarPointKey
import com.lyricautopsy.app.grammar.GRAMMAR_PACK_SCHEMA_VERSION
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 17 on device: repeated MERGE and REPLACE imports into an existing
 * library with overlapping Songs, changed local row ids, local learner data,
 * local-only versions/clips and real Room persistence.
 */
@RunWith(AndroidJUnit4::class)
class MigrationImportMergeDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val cleanups = mutableListOf<() -> Unit>()

    @After
    fun cleanUp() {
        cleanups.asReversed().forEach { runCatching(it) }
        cleanups.clear()
    }

    @Test
    fun mergeKeepsLocalLabelsChoicesRecordingAndLearnerDataAndAddsMissingVersions() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "merge-source-$suffix.db"
        val targetName = "merge-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        seedSource(source)
        val assembly = assemble(source)
        val packageBytes = assembly.packageText.toByteArray(Charsets.UTF_8)

        val target = openDatabase(targetName)
        val localIds = seedTarget(target)
        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val before = rowCounts(target)
        val read = service.preview { ByteArrayInputStream(packageBytes) }
        val ready = read as? MigrationImportRead.Ready
            ?: throw AssertionError("package rejected: ${(read as MigrationImportRead.Rejected).reason}")
        assertEquals(V1, ready.expectedActiveVersions[SOURCE_SONG])
        assertEquals(2, ready.preview.schemaVersion)
        assertEquals(2, ready.preview.summary.tracks)
        assertEquals(3, ready.preview.summary.lyricVersions)
        assertEquals(1, ready.preview.summary.lexemes)
        assertEquals(2, ready.preview.summary.practiceClips)
        assertTrue("preview must be read-only", before == rowCounts(target))
        assertFalse("MERGE preview must not be blocked: ${ready.preview.conflicts}", ready.preview.isBlocked)
        val conflictKinds = ready.preview.conflicts.map { it.kind }.toSet()
        assertTrue(conflictKinds.contains(MigrationImportConflictKind.TRACK_UUID_EXISTS))
        assertTrue(conflictKinds.contains(MigrationImportConflictKind.LYRIC_VERSION_EXISTS))
        assertTrue(conflictKinds.contains(MigrationImportConflictKind.LEXEME_UUID_EXISTS))
        assertTrue(conflictKinds.contains(MigrationImportConflictKind.REVIEW_STATE_EXISTS))
        assertTrue(conflictKinds.contains(MigrationImportConflictKind.USER_CONTENT_EXISTS))
        assertTrue(conflictKinds.contains(MigrationImportConflictKind.GRAMMAR_PACK_EXISTS))

        val result = service.confirm(
            MigrationImportPrepared(ready) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.MERGE,
        )
        assertEquals(1, result.insertedTracks)
        assertEquals(1, result.keptTracks)

        target.close()
        source.close()
        val reopenedSource = openDatabase(sourceName)
        val reopenedTarget = openDatabase(targetName)

        // Local ids of the existing Song and lexeme were not replaced.
        assertEquals(localIds.trackId, reopenedTarget.migrationImportDao().trackIdFor(SOURCE_SONG))
        assertEquals(localIds.lexemeId, reopenedTarget.migrationImportDao().lexemeIdFor(LEXEME_UUID))
        assertNotEquals(
            reopenedSource.migrationImportDao().trackIdFor(SOURCE_SONG),
            reopenedTarget.migrationImportDao().trackIdFor(SOURCE_SONG),
        )

        // The Song row, recording and duration are the retained local ones.
        assertEquals(
            listOf(listOf("本地标题", "本地歌手", "200000", "en", "0", "fp-$SOURCE_SONG")),
            rows(
                reopenedTarget,
                "SELECT title, artist, durationMs, primaryLanguage, isMixedLanguage, sourceFingerprint " +
                    "FROM tracks WHERE externalUuid = ?",
                SOURCE_SONG,
            ),
        )
        assertEquals(
            listOf(listOf("content://local/actual-recording.mp3", "HEALTHY", "persisted")),
            rows(
                reopenedTarget,
                "SELECT ms.locator, ms.healthState, ms.permissionState FROM media_sources ms " +
                    "JOIN tracks t ON t.id = ms.trackId WHERE t.externalUuid = ? ORDER BY ms.id",
                SOURCE_SONG,
            ),
        )
        // MERGE keeps active V1 and hidden-translations choice.
        assertEquals(
            listOf(listOf(V1, "0")),
            rows(
                reopenedTarget,
                "SELECT s.activeVersionUuid, s.showTranslations FROM track_lyric_state s " +
                    "JOIN tracks t ON t.id = s.trackId WHERE t.externalUuid = ?",
                SOURCE_SONG,
            ),
        )
        // Local label preserved, missing V2 added, local-only version kept.
        assertEquals(
            listOf(
                listOf(LOCAL_EXTRA, "本地额外版本", "local.lrc", "en", "0", "NONE", null, "fp-local-extra"),
                listOf(V1, "我的旧版", "v1.lrc", "en", "0", "CUSTOM", "\t", "fp-v1"),
                listOf(V2, "导入标签 V2", "v2.lrc", "ja", "1", "SAME_TIME", null, "fp-v2"),
            ),
            rows(
                reopenedTarget,
                "SELECT v.versionUuid, v.displayName, v.fileName, v.primaryLanguage, " +
                    "v.isMixedLanguage, v.splitRule, v.separator, v.contentFingerprint " +
                    "FROM lyric_versions v JOIN tracks t ON t.id = v.trackId " +
                    "WHERE t.externalUuid = ? ORDER BY v.versionUuid",
                SOURCE_SONG,
            ),
        )
        assertEquals(V1_SOURCE, reopenedTarget.lyricVersionSourceDao().readSource(V1))
        assertEquals(V2_SOURCE, reopenedTarget.lyricVersionSourceDao().readSource(V2))
        // Lines: V2 added with identical line keys to V1; other versions kept.
        assertEquals(
            listOf(
                listOf("local-extra", "1"),
                listOf(V1, "2"),
                listOf(V2, "2"),
            ),
            rows(
                reopenedTarget,
                "SELECT ll.versionUuid, COUNT(*) FROM lyric_lines ll " +
                    "JOIN tracks t ON t.id = ll.trackId WHERE t.externalUuid = ? " +
                    "GROUP BY ll.versionUuid ORDER BY ll.versionUuid",
                SOURCE_SONG,
            ),
        )
        // Shared Song (new) was added with its own version and relink state.
        assertEquals(
            listOf(listOf("Shared Song", "150000", SHARED_V, "1")),
            rows(
                reopenedTarget,
                "SELECT t.title, t.durationMs, s.activeVersionUuid, s.showTranslations FROM tracks t " +
                    "JOIN track_lyric_state s ON s.trackId = t.id WHERE t.externalUuid = ?",
                SHARED_SONG,
            ),
        )
        assertEquals(
            listOf(listOf("STALE_PERMISSION", "RELINK_REQUIRED")),
            rows(
                reopenedTarget,
                "SELECT ms.healthState, ms.permissionState FROM media_sources ms " +
                    "JOIN tracks t ON t.id = ms.trackId WHERE t.externalUuid = ?",
                SHARED_SONG,
            ),
        )

        // Occurrences resolve to the exact version line, including both merge versions.
        assertEquals(
            listOf(
                listOf(SOURCE_SONG, V1, LINE_1, "来源 V1"),
                listOf(SOURCE_SONG, V2, LINE_1, "来源 V2"),
                listOf(SHARED_SONG, SHARED_V, SHARED_LINE, "共享来源"),
            ),
            rows(
                reopenedTarget,
                "SELECT t.externalUuid, ll.versionUuid, ll.lineKey, o.contextualMeaning " +
                    "FROM occurrences o JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
                    "JOIN tracks t ON t.id = ll.trackId JOIN lexemes l ON l.id = o.lexemeId " +
                    "WHERE l.externalUuid = ? ORDER BY t.externalUuid, ll.versionUuid",
                LEXEME_UUID,
            ),
        )

        // MERGE preserves the local schedule, note, override and paired review event,
        // while appending only missing imported history.
        assertEquals(
            listOf(listOf("AGAIN", "1700000000400", "1700007200000", "1", "1700000000400")),
            rows(
                reopenedTarget,
                "SELECT lastRating, lastReviewedAt, dueAt, reviewCount, updatedAt " +
                    "FROM review_states rs JOIN lexemes l ON l.id = rs.lexemeId WHERE l.externalUuid = ?",
                LEXEME_UUID,
            ),
        )
        assertEquals(
            listOf(
                listOf("local-event", "AGAIN", "AGAIN", "0", "0"),
                listOf("merge-event-1", "FUZZY", "KNOW", "1", "1"),
            ),
            rows(
                reopenedTarget,
                "SELECT e.externalUuid, e.initialRating, e.finalRating, e.wasRerated, e.detailOpened " +
                    "FROM review_events e JOIN lexemes l ON l.id = e.lexemeId " +
                    "WHERE l.externalUuid = ? ORDER BY e.externalUuid",
                LEXEME_UUID,
            ),
        )
        assertEquals(
            listOf(listOf("本地笔记", "LEARNING", "0", "1700000000450")),
            rows(
                reopenedTarget,
                "SELECT c.note, c.familiarity, c.hidden, c.updatedAt FROM user_lexeme_content c " +
                    "JOIN lexemes l ON l.id = c.lexemeId WHERE l.externalUuid = ?",
                LEXEME_UUID,
            ),
        )
        assertEquals(
            listOf(listOf("本地释义", "1700000000450")),
            rows(
                reopenedTarget,
                "SELECT value, updatedAt FROM user_overrides o JOIN lexemes l ON l.id = o.lexemeId " +
                    "WHERE l.externalUuid = ? AND o.field = 'MEANING'",
                LEXEME_UUID,
            ),
        )
        assertEquals(
            listOf(listOf("备份标签"), listOf("本地标签")),
            rows(
                reopenedTarget,
                "SELECT t.name FROM lexeme_tags lt JOIN lexemes l ON l.id = lt.lexemeId " +
                    "JOIN tags t ON t.tagId = lt.tagId WHERE l.externalUuid = ? ORDER BY t.name",
                LEXEME_UUID,
            ),
        )

        // Grammar packs and hidden markers keep their exact version ownership.
        assertEquals(
            listOf(
                listOf(SOURCE_SONG, V1, "zh", "local-fp-v1"),
                listOf(SOURCE_SONG, V2, "zh", "lyrics-$V2"),
            ),
            rows(
                reopenedTarget,
                "SELECT trackExternalUuid, versionUuid, explanationLanguage, lyricsFingerprint " +
                    "FROM grammar_packs WHERE trackExternalUuid = ? ORDER BY versionUuid",
                SOURCE_SONG,
            ),
        )
        assertEquals(
            listOf(
                listOf(SOURCE_SONG, V1, LINE_1, localHiddenPointKey()),
                listOf(SOURCE_SONG, V2, LINE_1, v2HiddenPointKey()),
                listOf(SHARED_SONG, SHARED_V, SHARED_LINE, sharedUnboundPointKey()),
            ),
            rows(
                reopenedTarget,
                "SELECT trackExternalUuid, versionUuid, lineKey, pointKey FROM hidden_grammar_points " +
                    "ORDER BY trackExternalUuid, versionUuid, pointKey",
            ),
        )
        // Grammar pack points changed only for the imported V2 version.
        assertEquals(
            listOf(listOf("本地 V1 说明"), listOf("备份 V2 说明")),
            rows(
                reopenedTarget,
                "SELECT gpp.explanation FROM grammar_pack_points gpp " +
                    "JOIN grammar_pack_lines gpl ON gpl.id = gpp.lineId " +
                    "JOIN grammar_packs gp ON gp.id = gpl.packId " +
                    "WHERE gp.trackExternalUuid = ? ORDER BY gp.versionUuid",
                SOURCE_SONG,
            ),
        )

        // Local-only clip stays attached to its own version; imported clips are
        // added exactly once and live pointers resolve the exact V2 line/Occurrence.
        assertEquals(
            listOf(
                listOf("local-clip", SOURCE_SONG, "local-extra", "ATTACHED", "local-extra", null, null),
                listOf("pkg-clip-detached", SOURCE_SONG, "deleted-version-x", "DETACHED", null, null, null),
                listOf("pkg-clip-live", SOURCE_SONG, V2, "ATTACHED", V2, LEXEME_UUID, "22"),
            ),
            rows(
                reopenedTarget,
                "SELECT c.externalUuid, t.externalUuid, c.sourceVersionUuid, " +
                    "CASE WHEN c.lyricLineId IS NULL THEN 'DETACHED' ELSE 'ATTACHED' END, " +
                    "ll.versionUuid, l.externalUuid, o.utf16Start FROM practice_clips c " +
                    "JOIN tracks t ON t.id = c.trackId " +
                    "LEFT JOIN lyric_lines ll ON ll.id = c.lyricLineId " +
                    "LEFT JOIN occurrences o ON o.id = c.occurrenceId " +
                    "LEFT JOIN lexemes l ON l.id = o.lexemeId ORDER BY c.externalUuid",
            ),
        )

        // Repeating the same MERGE import adds nothing and keeps every identity.
        val snapshotAfterFirst = semanticLibrarySnapshot(reopenedTarget)
        val reopenedService = DefaultMigrationImportService(
            reopenedTarget.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val repeated = reopenedService.confirm(
            MigrationImportPrepared(ready) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.MERGE,
        )
        assertEquals(0, repeated.insertedTracks)
        assertEquals(2, repeated.keptTracks)
        assertEquals(snapshotAfterFirst, semanticLibrarySnapshot(reopenedTarget))

        reopenedTarget.close()
        val reopenedAgain = openDatabase(targetName)
        assertEquals(snapshotAfterFirst, semanticLibrarySnapshot(reopenedAgain))
    }

    @Test
    fun replaceAdoptsImportedChoicesLabelsVisibilityAndMutableDataWithoutReplacingSongRow() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "replace-source-$suffix.db"
        val targetName = "replace-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        seedSource(source)
        val assembly = assemble(source)
        val packageBytes = assembly.packageText.toByteArray(Charsets.UTF_8)

        val target = openDatabase(targetName)
        val localIds = seedTarget(target)
        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val read = service.preview { ByteArrayInputStream(packageBytes) }
        val ready = read as? MigrationImportRead.Ready
            ?: throw AssertionError("package rejected: ${(read as MigrationImportRead.Rejected).reason}")
        assertEquals(V1, ready.expectedActiveVersions[SOURCE_SONG])
        assertFalse(ready.preview.isBlocked)

        service.confirm(
            MigrationImportPrepared(ready) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.REPLACE,
        )
        target.close()
        source.close()
        val reopened = openDatabase(targetName)

        // Song row is updated in place (same local id), never replaced; the
        // retained local recording keeps its matching local duration.
        assertEquals(localIds.trackId, reopened.migrationImportDao().trackIdFor(SOURCE_SONG))
        assertEquals(localIds.lexemeId, reopened.migrationImportDao().lexemeIdFor(LEXEME_UUID))
        assertEquals(
            listOf(listOf("Source Song", "Source Artist", "200000", "ja", "1", "fp-$SOURCE_SONG")),
            rows(
                reopened,
                "SELECT title, artist, durationMs, primaryLanguage, isMixedLanguage, sourceFingerprint " +
                    "FROM tracks WHERE externalUuid = ?",
                SOURCE_SONG,
            ),
        )
        assertEquals(
            listOf(listOf("content://local/actual-recording.mp3", "HEALTHY", "persisted")),
            rows(
                reopened,
                "SELECT ms.locator, ms.healthState, ms.permissionState FROM media_sources ms " +
                    "JOIN tracks t ON t.id = ms.trackId WHERE t.externalUuid = ? ORDER BY ms.id",
                SOURCE_SONG,
            ),
        )
        // REPLACE adopts imported active version + visibility and projection.
        assertEquals(
            listOf(listOf(V2, "1")),
            rows(
                reopened,
                "SELECT s.activeVersionUuid, s.showTranslations FROM track_lyric_state s " +
                    "JOIN tracks t ON t.id = s.trackId WHERE t.externalUuid = ?",
                SOURCE_SONG,
            ),
        )
        // Imported labels adopted; the local-only version is still present.
        assertEquals(
            listOf(
                listOf(LOCAL_EXTRA, "本地额外版本", "local.lrc", "en", "0", "NONE", null, "fp-local-extra"),
                listOf(V1, "导入标签 V1", "v1.lrc", "en", "0", "CUSTOM", "\t", "fp-v1"),
                listOf(V2, "导入标签 V2", "v2.lrc", "ja", "1", "SAME_TIME", null, "fp-v2"),
            ),
            rows(
                reopened,
                "SELECT v.versionUuid, v.displayName, v.fileName, v.primaryLanguage, " +
                    "v.isMixedLanguage, v.splitRule, v.separator, v.contentFingerprint " +
                    "FROM lyric_versions v JOIN tracks t ON t.id = v.trackId " +
                    "WHERE t.externalUuid = ? ORDER BY v.versionUuid",
                SOURCE_SONG,
            ),
        )
        assertEquals(V1_SOURCE, reopened.lyricVersionSourceDao().readSource(V1))
        assertEquals(V2_SOURCE, reopened.lyricVersionSourceDao().readSource(V2))
        assertEquals(
            listOf(listOf("local-extra", "1"), listOf(V1, "2"), listOf(V2, "2")),
            rows(
                reopened,
                "SELECT ll.versionUuid, COUNT(*) FROM lyric_lines ll " +
                    "JOIN tracks t ON t.id = ll.trackId WHERE t.externalUuid = ? " +
                    "GROUP BY ll.versionUuid ORDER BY ll.versionUuid",
                SOURCE_SONG,
            ),
        )

        // REPLACE adopts conflicting learner data on the same lexeme row.
        assertEquals(
            listOf(listOf("KNOW", "1700000000500", "1700086500000", "3", "1700000000500")),
            rows(
                reopened,
                "SELECT lastRating, lastReviewedAt, dueAt, reviewCount, updatedAt " +
                    "FROM review_states rs JOIN lexemes l ON l.id = rs.lexemeId WHERE l.externalUuid = ?",
                LEXEME_UUID,
            ),
        )
        assertEquals(
            listOf(listOf("备份笔记", "KNOWN", "0", "1700000000600")),
            rows(
                reopened,
                "SELECT c.note, c.familiarity, c.hidden, c.updatedAt FROM user_lexeme_content c " +
                    "JOIN lexemes l ON l.id = c.lexemeId WHERE l.externalUuid = ?",
                LEXEME_UUID,
            ),
        )
        assertEquals(
            listOf(listOf("备份释义", "1700000000600")),
            rows(
                reopened,
                "SELECT value, updatedAt FROM user_overrides o JOIN lexemes l ON l.id = o.lexemeId " +
                    "WHERE l.externalUuid = ? AND o.field = 'MEANING'",
                LEXEME_UUID,
            ),
        )
        // History is only appended: both local and imported events survive once.
        assertEquals(
            listOf(
                listOf("local-event", "AGAIN", "AGAIN", "0", "0"),
                listOf("merge-event-1", "FUZZY", "KNOW", "1", "1"),
            ),
            rows(
                reopened,
                "SELECT e.externalUuid, e.initialRating, e.finalRating, e.wasRerated, e.detailOpened " +
                    "FROM review_events e JOIN lexemes l ON l.id = e.lexemeId " +
                    "WHERE l.externalUuid = ? ORDER BY e.externalUuid",
                LEXEME_UUID,
            ),
        )
        // The conflicting V1 Grammar Pack was replaced by the backup's content;
        // V2 was inserted. Hidden markers stay with their own versions.
        assertEquals(
            listOf(
                listOf(SOURCE_SONG, V1, "zh", "lyrics-$V1"),
                listOf(SOURCE_SONG, V2, "zh", "lyrics-$V2"),
            ),
            rows(
                reopened,
                "SELECT trackExternalUuid, versionUuid, explanationLanguage, lyricsFingerprint " +
                    "FROM grammar_packs WHERE trackExternalUuid = ? ORDER BY versionUuid",
                SOURCE_SONG,
            ),
        )
        assertEquals(
            listOf(
                listOf(SOURCE_SONG, V1, LINE_1, localHiddenPointKey()),
                listOf(SOURCE_SONG, V1, LINE_1, v1HiddenPointKey()),
                listOf(SOURCE_SONG, V2, LINE_1, v2HiddenPointKey()),
                listOf(SHARED_SONG, SHARED_V, SHARED_LINE, sharedUnboundPointKey()),
            ),
            rows(
                reopened,
                "SELECT trackExternalUuid, versionUuid, lineKey, pointKey FROM hidden_grammar_points " +
                    "ORDER BY trackExternalUuid, versionUuid, pointKey",
            ),
        )
        assertEquals(
            listOf(listOf("备份 V1 说明"), listOf("备份 V2 说明")),
            rows(
                reopened,
                "SELECT gpp.explanation FROM grammar_pack_points gpp " +
                    "JOIN grammar_pack_lines gpl ON gpl.id = gpp.lineId " +
                    "JOIN grammar_packs gp ON gp.id = gpl.packId " +
                    "WHERE gp.trackExternalUuid = ? ORDER BY gp.versionUuid",
                SOURCE_SONG,
            ),
        )
        assertEquals(
            listOf(
                listOf("local-clip", SOURCE_SONG, "local-extra", "ATTACHED", "local-extra", null, null),
                listOf("pkg-clip-detached", SOURCE_SONG, "deleted-version-x", "DETACHED", null, null, null),
                listOf("pkg-clip-live", SOURCE_SONG, V2, "ATTACHED", V2, LEXEME_UUID, "22"),
            ),
            rows(
                reopened,
                "SELECT c.externalUuid, t.externalUuid, c.sourceVersionUuid, " +
                    "CASE WHEN c.lyricLineId IS NULL THEN 'DETACHED' ELSE 'ATTACHED' END, " +
                    "ll.versionUuid, l.externalUuid, o.utf16Start FROM practice_clips c " +
                    "JOIN tracks t ON t.id = c.trackId " +
                    "LEFT JOIN lyric_lines ll ON ll.id = c.lyricLineId " +
                    "LEFT JOIN occurrences o ON o.id = c.occurrenceId " +
                    "LEFT JOIN lexemes l ON l.id = o.lexemeId ORDER BY c.externalUuid",
            ),
        )

        // Repeating the same REPLACE import is idempotent.
        val snapshotAfterFirst = semanticLibrarySnapshot(reopened)
        // The learner previews again before repeating, so REPLACE captures the
        // current V2 selection rather than reusing stale V1 preview state.
        val repeatedService = DefaultMigrationImportService(
            reopened.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val repeatedPreview = repeatedService.preview { ByteArrayInputStream(packageBytes) }
            as MigrationImportRead.Ready
        val restoredTrackId = reopened.migrationImportDao().trackIdFor(SOURCE_SONG)!!
        assertEquals(1, reopened.trackLyricStateDao().setShowTranslations(restoredTrackId, false))
        val repeated = repeatedService.confirm(
            MigrationImportPrepared(repeatedPreview) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.REPLACE,
        )
        assertEquals(0, repeated.insertedTracks)
        assertEquals(2, repeated.keptTracks)
        assertEquals(snapshotAfterFirst, semanticLibrarySnapshot(reopened))
        reopened.close()
        val reopenedAgain = openDatabase(targetName)
        assertEquals(snapshotAfterFirst, semanticLibrarySnapshot(reopenedAgain))
    }

    @Test
    fun replaceV2ProjectionFailureRollsBackSelectionVisibilityAndLanguageAfterReopen() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "replace-projection-source-$suffix.db"
        val targetName = "replace-projection-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        seedSource(source)
        val packageBytes = assemble(source).packageText.toByteArray(Charsets.UTF_8)
        val target = openDatabase(targetName)
        seedTarget(target)
        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val ready = service.preview { ByteArrayInputStream(packageBytes) } as? MigrationImportRead.Ready
            ?: throw AssertionError("package rejected")
        target.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_restore_projection BEFORE UPDATE OF primaryLanguage ON tracks " +
                "BEGIN SELECT RAISE(ABORT, 'injected projection failure'); END",
        )
        var failure: Throwable? = null
        try {
            service.confirm(
                MigrationImportPrepared(ready) { ByteArrayInputStream(packageBytes) },
                MigrationImportMode.REPLACE,
            )
        } catch (caught: Throwable) {
            failure = caught
        }
        assertTrue("expected injected projection failure, got $failure", failure != null)
        target.close()
        source.close()
        val reopened = openDatabase(targetName)
        assertEquals(listOf(listOf(V1, "0")), rows(
            reopened,
            "SELECT s.activeVersionUuid, s.showTranslations FROM track_lyric_state s " +
                "JOIN tracks t ON t.id = s.trackId WHERE t.externalUuid = ?",
            SOURCE_SONG,
        ))
        assertEquals(listOf(listOf("en", "0")), rows(
            reopened,
            "SELECT primaryLanguage, isMixedLanguage FROM tracks WHERE externalUuid = ?",
            SOURCE_SONG,
        ))
        assertEquals(1L, rows(
            reopened,
            "SELECT COUNT(*) FROM tracks WHERE externalUuid = ?",
            "unrelated-track",
        ).single().single()?.toLong())
    }

    @Test
    fun v2RestoreRejectsMissingExistingStateInBothModesAfterPreview() = runBlocking {
        for (mode in MigrationImportMode.entries) {
            val suffix = "${mode.name.lowercase()}-${System.nanoTime()}"
            val sourceName = "missing-state-source-$suffix.db"
            val targetName = "missing-state-target-$suffix.db"
            trackDatabases(sourceName, targetName)
            val source = openDatabase(sourceName)
            seedSource(source)
            val packageBytes = assemble(source).packageText.toByteArray(Charsets.UTF_8)
            val target = openDatabase(targetName)
            seedTarget(target)
            val service = DefaultMigrationImportService(
                target.migrationImportDao(), InMemoryMigrationImportAudioStore(),
            )
            val ready = service.preview { ByteArrayInputStream(packageBytes) } as? MigrationImportRead.Ready
                ?: throw AssertionError("package rejected")
            val originalCounts = rowCounts(target)
            val trackId = target.migrationImportDao().trackIdFor(SOURCE_SONG)!!
            target.openHelper.writableDatabase.execSQL(
                "DELETE FROM track_lyric_state WHERE trackId = ?", arrayOf(trackId),
            )
            val countsWithoutState = rowCounts(target)
            var failure: Throwable? = null
            try {
                service.confirm(
                    MigrationImportPrepared(ready) { ByteArrayInputStream(packageBytes) }, mode,
                )
            } catch (caught: Throwable) {
                failure = caught
            }
            assertTrue("$mode should reject missing state", failure is IllegalStateException)
            target.close()
            source.close()
            val reopened = openDatabase(targetName)
            assertEquals(countsWithoutState, rowCounts(reopened))
            assertEquals(0, rows(
                reopened,
                "SELECT COUNT(*) FROM track_lyric_state WHERE trackId = ?",
                trackId.toString(),
            ).single().single()?.toInt())
            assertEquals(originalCounts.getValue("tracks"), rowCounts(reopened).getValue("tracks"))
            assertEquals(1L, rows(
                reopened,
                "SELECT COUNT(*) FROM tracks WHERE externalUuid = ?", "unrelated-track",
            ).single().single()?.toLong())
        }
    }

    @Test
    fun v2ReplaceRejectsSelectionChangedAfterPreviewWithoutTouchingLibrary() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "stale-selection-source-$suffix.db"
        val targetName = "stale-selection-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        seedSource(source)
        val assembly = assemble(source, MigrationMediaPolicy.WITH_AUDIO)
        val packageBytes = ByteArrayOutputStream().use { output ->
            MigrationPackageContainer.write(
                output = output,
                manifestText = assembly.packageText,
                audio = assembly.audio.included.map { it.entryName to AUDIO_BYTES },
            )
            output.toByteArray()
        }
        val audioDir = File(context.cacheDir, "stale-selection-audio-$suffix").apply { assertTrue(mkdirs()) }
        cleanups += { audioDir.deleteRecursively() }
        val keepFile = File(audioDir, "unrelated.keep").apply { writeText("keep") }
        val target = openDatabase(targetName)
        seedTarget(target)
        val service = DefaultMigrationImportService(
            target.migrationImportDao(), FileMigrationImportAudioStore(audioDir),
        )
        val ready = service.preview { ByteArrayInputStream(packageBytes) } as? MigrationImportRead.Ready
            ?: throw AssertionError("package rejected")
        val trackId = target.migrationImportDao().trackIdFor(SOURCE_SONG)!!
        assertEquals(
            LyricVersionActivationResult.SWITCHED,
            target.trackLyricStateDao().activateFromSelection(trackId, V1, LOCAL_EXTRA),
        )
        val before = rowCounts(target)
        val semanticBefore = semanticLibrarySnapshot(target)
        var failure: Throwable? = null
        try {
            service.confirm(
                MigrationImportPrepared(ready) { ByteArrayInputStream(packageBytes) },
                MigrationImportMode.REPLACE,
            )
        } catch (caught: Throwable) {
            failure = caught
        }
        assertTrue("stale selection must reject", failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().contains("选择已变化"))
        assertEquals(listOf(keepFile.name), audioDir.walkTopDown().filter { it.isFile }
            .map { it.relativeTo(audioDir).path }.toList())
        target.close()
        source.close()
        val reopened = openDatabase(targetName)
        assertEquals(before, rowCounts(reopened))
        assertEquals(semanticBefore, semanticLibrarySnapshot(reopened))
        assertEquals(listOf(listOf(LOCAL_EXTRA, "0")), rows(
            reopened,
            "SELECT s.activeVersionUuid, s.showTranslations FROM track_lyric_state s " +
                "JOIN tracks t ON t.id = s.trackId WHERE t.externalUuid = ?", SOURCE_SONG,
        ))
        assertTrue(keepFile.exists())
        assertEquals("keep", keepFile.readText())
        assertEquals(listOf(keepFile.name), audioDir.walkTopDown().filter { it.isFile }
            .map { it.relativeTo(audioDir).path }.toList())
    }

    @Test
    fun distinctVersionUuidsWithEqualDigestsAreBothStored() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "digest-source-$suffix.db"
        val targetName = "digest-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        seedSource(source)
        val assembly = assemble(source)
        val packageBytes = assembly.packageText.toByteArray(Charsets.UTF_8)
        val target = openDatabase(targetName)
        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val ready = service.preview { ByteArrayInputStream(packageBytes) }
            as? MigrationImportRead.Ready ?: throw AssertionError("preview rejected")
        assertEquals(3, ready.snapshot.lyricVersions.size)
        val sameDigest = ready.snapshot.copy(
            lyricVersions = ready.snapshot.lyricVersions.map { it.copy(contentFingerprint = "same-digest") },
        )
        target.migrationImportDao().applyImport(sameDigest, MigrationImportMode.MERGE, emptyMap(), emptyMap())
        target.close()
        val reopened = openDatabase(targetName)
        val trackId = reopened.migrationImportDao().trackIdFor(SOURCE_SONG)!!
        val versions = reopened.lyricVersionDao().versionsForTrack(trackId)
        assertEquals(setOf(V1, V2), versions.map { it.versionUuid }.toSet())
        assertTrue(versions.all { it.contentFingerprint == "same-digest" })
        assertEquals(
            listOf(listOf(V1, "2"), listOf(V2, "2")),
            rows(
                reopened,
                "SELECT ll.versionUuid, COUNT(*) FROM lyric_lines ll WHERE ll.trackId = ? " +
                    "GROUP BY ll.versionUuid ORDER BY ll.versionUuid",
                trackId.toString(),
            ),
        )
        // Re-importing the same equal-digest package stays idempotent.
        val before = rowCounts(reopened)
        reopened.migrationImportDao().applyImport(sameDigest, MigrationImportMode.MERGE, emptyMap(), emptyMap())
        assertEquals(before, rowCounts(reopened))
    }

    @Test
    fun alteredImmutableContentAndConflictingClipBlockAndStaleConfirmRollsBack() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "block-source-$suffix.db"
        val targetName = "block-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        seedSource(source)
        val packageBytes = assemble(source).packageText.toByteArray(Charsets.UTF_8)
        val target = openDatabase(targetName)
        seedTarget(target)
        // Alter local immutable content under the shared V1 UUID with no
        // fingerprint, and add a conflicting clip UUID.
        target.openHelper.writableDatabase.execSQL(
            "UPDATE lyric_lines SET normalizedText = 'Altered local lyric' " +
                "WHERE versionUuid = ? AND lineKey = ?",
            arrayOf(V1, LINE_1),
        )
        target.openHelper.writableDatabase.execSQL(
            "UPDATE lyric_versions SET contentFingerprint = NULL WHERE versionUuid = ?",
            arrayOf(V1),
        )
        val targetTrackId = target.migrationImportDao().trackIdFor(SOURCE_SONG)!!
        val localExtraLineId = lineId(target, targetTrackId, LOCAL_EXTRA, EXTRA_LINE)
        target.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "pkg-clip-live",
                trackId = targetTrackId,
                sourceVersionUuid = LOCAL_EXTRA,
                lyricLineId = localExtraLineId,
                lineKey = EXTRA_LINE,
                lineOrder = 1,
                contextText = "conflicting local clip",
                occurrenceId = null,
                utf16Start = null,
                utf16End = null,
                selectedText = null,
                name = "冲突片段",
                startMs = 9_000L,
                endMs = 9_500L,
                source = "歌曲精听",
                estimated = false,
                createdAt = BASE_TIME + 60L,
            ),
        )
        val before = rowCounts(target)
        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val read = service.preview { ByteArrayInputStream(packageBytes) }
        val ready = read as? MigrationImportRead.Ready
            ?: throw AssertionError("preview rejected: ${(read as MigrationImportRead.Rejected).reason}")
        assertTrue(ready.preview.isBlocked)
        assertTrue(
            ready.preview.conflicts.any {
                it.kind == MigrationImportConflictKind.LYRIC_VERSION_CONTENT_CONFLICT && it.blocking
            },
        )
        assertTrue(
            ready.preview.conflicts.any {
                it.kind == MigrationImportConflictKind.PRACTICE_CLIP_CONTENT_CONFLICT && it.blocking
            },
        )

        // Even a stale preview whose conflicts were cleared must not write anything.
        var failure: Throwable? = null
        try {
            service.confirm(
                MigrationImportPrepared(ready.copy(preview = ready.preview.copy(conflicts = emptyList()))) {
                    ByteArrayInputStream(packageBytes)
                },
                MigrationImportMode.MERGE,
            )
        } catch (caught: Throwable) {
            failure = caught
        }
        assertTrue("expected conflict rollback, got $failure", failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().contains("冲突"))
        assertEquals(before, rowCounts(target))
        assertNull(target.migrationImportDao().trackIdFor(SHARED_SONG))
    }

    @Test
    fun fingerprintCollisionForeignKeyOwnerAndLexemeIdentityConflictsBlock() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "conflict-source-$suffix.db"
        val targetName = "conflict-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        seedSource(source)
        val packageBytes = assemble(source).packageText.toByteArray(Charsets.UTF_8)

        // 1) Same fingerprint, different immutable lines -> collision.
        val collisionTarget = openDatabase(targetName)
        seedTarget(collisionTarget)
        collisionTarget.openHelper.writableDatabase.execSQL(
            "UPDATE lyric_lines SET normalizedText = 'Altered local lyric' " +
                "WHERE versionUuid = ? AND lineKey = ?",
            arrayOf(V1, LINE_1),
        )
        val collisionRead = DefaultMigrationImportService(
            collisionTarget.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        ).preview { ByteArrayInputStream(packageBytes) } as MigrationImportRead.Ready
        assertTrue(
            collisionRead.preview.conflicts.any {
                it.kind == MigrationImportConflictKind.LYRIC_VERSION_FINGERPRINT_COLLISION && it.blocking
            },
        )
        // Lexeme identity conflict: same UUID locally, different form.
        collisionTarget.openHelper.writableDatabase.execSQL(
            "UPDATE lexemes SET normalizedForm = 'lingar' WHERE externalUuid = ?",
            arrayOf(LEXEME_UUID),
        )
        val identityRead = DefaultMigrationImportService(
            collisionTarget.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        ).preview { ByteArrayInputStream(packageBytes) } as MigrationImportRead.Ready
        assertTrue(
            identityRead.preview.conflicts.any {
                it.kind == MigrationImportConflictKind.LEXEME_IDENTITY_CONFLICT && it.blocking
            },
        )
        collisionTarget.close()

        // 2) Fresh target where the package's V1 UUID belongs to another Song.
        val foreignName = "conflict-foreign-$suffix.db"
        cleanups += { deleteDatabase(foreignName) }
        val foreignTarget = openDatabase(foreignName)
        val ownerTrackId = foreignTarget.trackDao().insertTrackRow(
            TrackEntity(
                externalUuid = "foreign-owner-song",
                title = "Foreign Owner",
                artist = null,
                durationMs = 10_000L,
                primaryLanguage = "en",
                sourceFingerprint = "fp-foreign-owner",
                createdAt = BASE_TIME,
            ),
        )
        foreignTarget.trackDao().insertLyricVersion(
            LyricVersionEntity(
                versionUuid = V1,
                trackId = ownerTrackId,
                displayName = "foreign v1",
                fileName = null,
                primaryLanguage = "en",
                isMixedLanguage = false,
                splitRule = "NONE",
                separator = null,
                contentFingerprint = null,
                createdAt = BASE_TIME,
            ),
        )
        foreignTarget.trackDao().insertTrackLyricState(
            TrackLyricStateEntity(trackId = ownerTrackId, activeVersionUuid = V1, showTranslations = true),
        )
        val beforeForeign = rowCounts(foreignTarget)
        val foreignService = DefaultMigrationImportService(
            foreignTarget.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val foreignRead = foreignService.preview { ByteArrayInputStream(packageBytes) }
            as MigrationImportRead.Ready
        assertTrue(
            foreignRead.preview.conflicts.any {
                it.kind == MigrationImportConflictKind.LYRIC_VERSION_FOREIGN_OWNER && it.blocking
            },
        )
        var foreignFailure: Throwable? = null
        try {
            foreignService.confirm(
                MigrationImportPrepared(
                    foreignRead.copy(preview = foreignRead.preview.copy(conflicts = emptyList())),
                ) { ByteArrayInputStream(packageBytes) },
                MigrationImportMode.REPLACE,
            )
        } catch (caught: Throwable) {
            foreignFailure = caught
        }
        assertTrue("expected foreign-owner rejection, got $foreignFailure", foreignFailure is IllegalStateException)
        assertTrue(foreignFailure?.message.orEmpty().contains("foreign-owner-song"))
        assertEquals(beforeForeign, rowCounts(foreignTarget))
        foreignTarget.close()
    }

    @Test
    fun lateFailureRollsBackExistingLibraryAndDiscardsOnlyThisAttemptsStagedAudio() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "late-source-$suffix.db"
        val targetName = "late-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        val source = openDatabase(sourceName)
        seedSource(source)
        val assembly = assemble(source, MigrationMediaPolicy.WITH_AUDIO)
        val included = assembly.audio.included
        assertTrue("source must pack audio", included.size >= 2)
        val zipBytes = ByteArrayOutputStream().use { output ->
            MigrationPackageContainer.write(
                output = output,
                manifestText = assembly.packageText,
                audio = included.map { entry -> entry.entryName to AUDIO_BYTES },
            )
            output.toByteArray()
        }
        val audioDir = File(context.cacheDir, "merge-late-audio-$suffix").apply {
            assertTrue(mkdirs())
        }
        cleanups += { audioDir.deleteRecursively() }
        val keepFile = File(audioDir, "unrelated-attempt.keep").apply { writeText("keep") }
        val target = openDatabase(targetName)
        seedTarget(target)
        val before = rowCounts(target)
        val semanticBefore = semanticLibrarySnapshot(target)
        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            FileMigrationImportAudioStore(audioDir),
        )
        val ready = service.preview { ByteArrayInputStream(zipBytes) } as? MigrationImportRead.Ready
            ?: throw AssertionError("packed package rejected")
        assertTrue(ready.preview.packedAudioCount >= 2)
        val corrupted = ready.copy(
            snapshot = ready.snapshot.copy(
                practiceClips = ready.snapshot.practiceClips.map { clip ->
                    if (clip.externalUuid == "pkg-clip-live") clip.copy(liveOccurrenceStart = 999) else clip
                },
            ),
        )
        var failure: Throwable? = null
        try {
            service.confirm(
                MigrationImportPrepared(corrupted) { ByteArrayInputStream(zipBytes) },
                MigrationImportMode.MERGE,
            )
        } catch (caught: Throwable) {
            failure = caught
        }
        assertTrue("expected late clip failure, got $failure", failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().contains("pkg-clip-live"))
        assertEquals(before, rowCounts(target))
        assertEquals(semanticBefore, semanticLibrarySnapshot(target))
        val stagedAfterFailure = audioDir.walkTopDown().filter { it.isFile }
            .map { it.relativeTo(audioDir).path }.toList()
        assertEquals(listOf(keepFile.name), stagedAfterFailure)
        assertEquals("keep", keepFile.readText())

        // The untouched preview retries and stores only the new attempt's audio.
        val retry = service.confirm(
            MigrationImportPrepared(ready) { ByteArrayInputStream(zipBytes) },
            MigrationImportMode.MERGE,
        )
        assertEquals(1, retry.insertedTracks)
        val sharedTrackId = target.migrationImportDao().trackIdFor(SHARED_SONG)!!
        val restoredMedia = target.trackDao().mediaSourcesForTrack(sharedTrackId).single()
        assertEquals("APP_PRIVATE", restoredMedia.permissionState)
        assertEquals(MediaHealthState.HEALTHY.storageKey, restoredMedia.healthState)
        assertTrue(restoredMedia.locator.startsWith("file://"))
        assertTrue(File(restoredMedia.locator.removePrefix("file://")).exists())
        // The existing Song's recording was never replaced by the packed copy.
        val existingMedia = target.trackDao().mediaSourcesForTrack(
            target.migrationImportDao().trackIdFor(SOURCE_SONG)!!,
        ).single()
        assertEquals("content://local/actual-recording.mp3", existingMedia.locator)
        assertTrue(keepFile.exists())
    }

    private data class LocalIds(val trackId: Long, val lexemeId: Long)

    private suspend fun seedTarget(database: LyricAutopsyDatabase): LocalIds {
        // Unrelated rows shift every auto-increment id in the target library.
        database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "unrelated-track",
                title = "Unrelated",
                artist = null,
                durationMs = 4_000L,
                primaryLanguage = "fr",
                isMixedLanguage = false,
                sourceFingerprint = "unrelated-fp",
                createdAt = 1L,
            ),
        )
        database.migrationImportDao().insertLexeme(
            LexemeEntity(
                externalUuid = "unrelated-lexeme",
                language = "fr",
                normalizedForm = "bonjour",
                displayForm = "bonjour",
                partOfSpeech = null,
                ipa = null,
                reading = null,
                baseMeaning = "你好",
                meaningSource = null,
                createdAt = 1L,
            ),
        )
        val trackId = database.trackDao().insertTrackRow(
            TrackEntity(
                externalUuid = SOURCE_SONG,
                title = "本地标题",
                artist = "本地歌手",
                durationMs = 200_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "fp-$SOURCE_SONG",
                createdAt = BASE_TIME,
            ),
        )
        database.trackDao().insertMediaSource(
            MediaSourceEntity(
                trackId = trackId,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://local/actual-recording.mp3",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "persisted",
                permissionDetail = null,
                createdAt = BASE_TIME + 1L,
            ),
        )
        database.trackDao().insertLyricVersion(
            LyricVersionEntity(
                versionUuid = V1,
                trackId = trackId,
                displayName = "我的旧版",
                fileName = "v1.lrc",
                primaryLanguage = "en",
                isMixedLanguage = false,
                splitRule = "CUSTOM",
                separator = "\t",
                contentFingerprint = "fp-v1",
                createdAt = BASE_TIME + 100L,
            ),
        )
        database.trackDao().insertLyricVersion(
            LyricVersionEntity(
                versionUuid = LOCAL_EXTRA,
                trackId = trackId,
                displayName = "本地额外版本",
                fileName = "local.lrc",
                primaryLanguage = "en",
                isMixedLanguage = false,
                splitRule = "NONE",
                separator = null,
                contentFingerprint = "fp-local-extra",
                createdAt = BASE_TIME + 50L,
            ),
        )
        database.trackDao().insertTrackLyricState(
            TrackLyricStateEntity(
                trackId = trackId,
                activeVersionUuid = V1,
                showTranslations = false,
            ),
        )
        database.lyricVersionSourceDao().saveSource(V1, V1_SOURCE)
        database.lyricVersionSourceDao().saveSource(LOCAL_EXTRA, LOCAL_EXTRA_SOURCE)
        database.trackDao().insertLyricLinesForVersion(trackId, V1, mergeV1Lines(trackId, V1))
        database.trackDao().insertLyricLinesForVersion(trackId, LOCAL_EXTRA, localExtraLines(trackId))
        val v1LineId = lineId(database, trackId, V1, LINE_1)

        val lexemeId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = LEXEME_UUID,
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
        database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = lexemeId,
                    lyricLineId = v1LineId,
                    language = "en",
                    surface = "linger",
                    utf16Start = 22,
                    utf16End = 28,
                    contextualMeaning = "来源 V1",
                    provenance = "DICTIONARY",
                    createdAt = BASE_TIME + 320L,
                ),
            ),
        )
        database.reviewStateDao().upsertState(
            ReviewStateEntity(
                lexemeId = lexemeId,
                lastRating = "AGAIN",
                lastReviewedAt = BASE_TIME + 400L,
                dueAt = BASE_TIME + 7_200_000L,
                reviewCount = 1,
                updatedAt = BASE_TIME + 400L,
            ),
        )
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO review_events (externalUuid, lexemeId, initialRating, finalRating, " +
                "wasRerated, detailOpened, occurredAt, responseTimeMs, schedulerVersion) " +
                "VALUES (?, ?, 'AGAIN', 'AGAIN', 0, 0, ?, 1200, 'v1')",
            arrayOf("local-event", lexemeId, BASE_TIME + 400L),
        )
        database.userContentDao().upsertContent(
            UserLexemeContentEntity(
                lexemeId = lexemeId,
                note = "本地笔记",
                familiarity = Familiarity.LEARNING.storageKey,
                hidden = false,
                updatedAt = BASE_TIME + 450L,
            ),
        )
        database.userContentDao().insertTag(TagEntity(name = "本地标签", createdAt = BASE_TIME + 450L))
        database.userContentDao().attachTag(lexemeId, "本地标签", BASE_TIME + 450L)
        database.userContentDao().upsertOverride(
            UserOverrideEntity(
                lexemeId = lexemeId,
                field = "MEANING",
                value = "本地释义",
                updatedAt = BASE_TIME + 450L,
            ),
        )
        // Local conflicting Grammar Pack + hidden marker for V1.
        val packId = database.grammarPackDao().insertPack(
            GrammarPackEntity(
                trackExternalUuid = SOURCE_SONG,
                schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
                source = "local-source",
                model = "local-model",
                promptVersion = "local-prompt",
                explanationLanguage = "zh",
                lyricsFingerprint = "local-fp-v1",
                trackFingerprint = "local-track-fp",
                primaryLanguage = "en",
                batchIndex = 1,
                batchTotal = 1,
                packGeneratedAt = BASE_TIME + 390L,
                importedAt = BASE_TIME + 400L,
                versionUuid = V1,
            ),
        )
        val packLineId = database.grammarPackDao().insertLine(
            GrammarPackLineEntity(
                packId = packId,
                lineKey = LINE_1,
                lineOrder = 1,
                text = "Every memory seems to linger",
                textHash = "local-hash",
                language = "en",
            ),
        )
        database.grammarPackDao().insertPoint(
            GrammarPackPointEntity(
                lineId = packLineId,
                type = "local",
                quote = "linger",
                explanation = "本地 V1 说明",
                order = 1,
                pointKey = localHiddenPointKey(),
            ),
        )
        database.userContentDao().insertHiddenGrammarPoint(
            HiddenGrammarPointEntity(
                trackExternalUuid = SOURCE_SONG,
                lineKey = LINE_1,
                pointKey = localHiddenPointKey(),
                createdAt = BASE_TIME + 410L,
                versionUuid = V1,
            ),
        )
        // Local-only clip attached to the local-only version's line.
        database.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "local-clip",
                trackId = trackId,
                sourceVersionUuid = LOCAL_EXTRA,
                lyricLineId = lineId(database, trackId, LOCAL_EXTRA, EXTRA_LINE),
                lineKey = EXTRA_LINE,
                lineOrder = 1,
                contextText = "Local only line",
                occurrenceId = null,
                utf16Start = null,
                utf16End = null,
                selectedText = null,
                name = "本地片段",
                startMs = 500L,
                endMs = 1_500L,
                source = "歌曲精听",
                estimated = false,
                createdAt = BASE_TIME + 60L,
            ),
        )
        return LocalIds(trackId = trackId, lexemeId = lexemeId)
    }

    private suspend fun seedSource(database: LyricAutopsyDatabase) {
        val trackId = database.trackDao().insertTrackRow(
            TrackEntity(
                externalUuid = SOURCE_SONG,
                title = "Source Song",
                artist = "Source Artist",
                durationMs = 180_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "fp-$SOURCE_SONG",
                createdAt = BASE_TIME,
            ),
        )
        database.trackDao().insertMediaSource(
            MediaSourceEntity(
                trackId = trackId,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://source/merge-song.mp3",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "persisted",
                permissionDetail = null,
                createdAt = BASE_TIME + 1L,
            ),
        )
        database.trackDao().insertLyricVersion(
            LyricVersionEntity(
                versionUuid = V1,
                trackId = trackId,
                displayName = "导入标签 V1",
                fileName = "v1.lrc",
                primaryLanguage = "en",
                isMixedLanguage = false,
                splitRule = "CUSTOM",
                separator = "\t",
                contentFingerprint = "fp-v1",
                createdAt = BASE_TIME + 100L,
            ),
        )
        database.trackDao().insertLyricVersion(
            LyricVersionEntity(
                versionUuid = V2,
                trackId = trackId,
                displayName = "导入标签 V2",
                fileName = "v2.lrc",
                primaryLanguage = "ja",
                isMixedLanguage = true,
                splitRule = "SAME_TIME",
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
        database.lyricVersionSourceDao().saveSource(V1, V1_SOURCE)
        database.lyricVersionSourceDao().saveSource(V2, V2_SOURCE)
        database.trackDao().insertLyricLinesForVersion(trackId, V1, mergeV1Lines(trackId, V1))
        database.trackDao().insertLyricLinesForVersion(trackId, V2, mergeV2Lines(trackId, V2))
        val v1LineId = lineId(database, trackId, V1, LINE_1)
        val v2LineId = lineId(database, trackId, V2, LINE_1)

        val sharedTrackId = database.trackDao().insertTrackRow(
            TrackEntity(
                externalUuid = SHARED_SONG,
                title = "Shared Song",
                artist = "Shared Artist",
                durationMs = 150_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "fp-$SHARED_SONG",
                createdAt = BASE_TIME + 1L,
            ),
        )
        database.trackDao().insertMediaSource(
            MediaSourceEntity(
                trackId = sharedTrackId,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://source/shared.mp3",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "persisted",
                permissionDetail = null,
                createdAt = BASE_TIME + 2L,
            ),
        )
        database.trackDao().insertLyricVersion(
            LyricVersionEntity(
                versionUuid = SHARED_V,
                trackId = sharedTrackId,
                displayName = "共享歌曲歌词",
                fileName = "shared.lrc",
                primaryLanguage = "en",
                isMixedLanguage = false,
                splitRule = "NONE",
                separator = null,
                contentFingerprint = "fp-shared-v1",
                createdAt = BASE_TIME + 150L,
            ),
        )
        database.trackDao().insertTrackLyricState(
            TrackLyricStateEntity(
                trackId = sharedTrackId,
                activeVersionUuid = SHARED_V,
                showTranslations = true,
            ),
        )
        database.lyricVersionSourceDao().saveSource(SHARED_V, SHARED_SOURCE)
        database.trackDao().insertLyricLinesForVersion(
            sharedTrackId,
            SHARED_V,
            listOf(
                LyricLineEntity(
                    trackId = sharedTrackId,
                    versionUuid = SHARED_V,
                    lineOrder = 1,
                    rawStartTimeMs = 2_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = "[00:02.00]Linger once more",
                    startTimeMs = 2_000L,
                    endTimeMs = 4_000L,
                    timingSource = "DERIVED",
                    normalizedText = "Linger once more",
                    language = "en",
                    inlineTimingMs = null,
                    validityState = "VALID",
                    lineKey = SHARED_LINE,
                    translationText = null,
                    translationRow = null,
                    inlineRangesJson = null,
                ),
            ),
        )
        val sharedLineId = lineId(database, sharedTrackId, SHARED_V, SHARED_LINE)

        val lexemeId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = LEXEME_UUID,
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
        val occurrenceIds = database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = lexemeId,
                    lyricLineId = v1LineId,
                    language = "en",
                    surface = "linger",
                    utf16Start = 22,
                    utf16End = 28,
                    contextualMeaning = "来源 V1",
                    provenance = "DICTIONARY",
                    createdAt = BASE_TIME + 320L,
                ),
                OccurrenceEntity(
                    lexemeId = lexemeId,
                    lyricLineId = v2LineId,
                    language = "en",
                    surface = "linger",
                    utf16Start = 22,
                    utf16End = 28,
                    contextualMeaning = "来源 V2",
                    provenance = "GENERATED",
                    createdAt = BASE_TIME + 330L,
                ),
                OccurrenceEntity(
                    lexemeId = lexemeId,
                    lyricLineId = sharedLineId,
                    language = "en",
                    surface = "Linger",
                    utf16Start = 0,
                    utf16End = 6,
                    contextualMeaning = "共享来源",
                    provenance = "DICTIONARY",
                    createdAt = BASE_TIME + 340L,
                ),
            ),
        )
        val v2OccurrenceId = occurrenceIds[1]

        database.reviewStateDao().upsertState(
            ReviewStateEntity(
                lexemeId = lexemeId,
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
                "VALUES ('merge-event-1', ?, 'FUZZY', 'KNOW', 1, 1, ?, 900, 'v1')",
            arrayOf(lexemeId, BASE_TIME + 500L),
        )
        database.userContentDao().upsertContent(
            UserLexemeContentEntity(
                lexemeId = lexemeId,
                note = "备份笔记",
                familiarity = Familiarity.KNOWN.storageKey,
                hidden = false,
                updatedAt = BASE_TIME + 600L,
            ),
        )
        database.userContentDao().insertTag(TagEntity(name = "备份标签", createdAt = BASE_TIME + 600L))
        database.userContentDao().attachTag(lexemeId, "备份标签", BASE_TIME + 600L)
        database.userContentDao().upsertOverride(
            UserOverrideEntity(
                lexemeId = lexemeId,
                field = "MEANING",
                value = "备份释义",
                updatedAt = BASE_TIME + 600L,
            ),
        )
        database.languagePackDao().insertIfAbsent(
            listOf(
                LanguagePackEntity(
                    language = "en",
                    version = "2024.10",
                    sizeBytes = 1_024L,
                    license = "CC0-1.0",
                    installationState = "INSTALLED",
                    updatedAt = BASE_TIME,
                ),
            ),
        )

        seedPack(
            database = database,
            trackExternalUuid = SOURCE_SONG,
            versionUuid = V1,
            lineKey = LINE_1,
            type = "tense",
            quote = "linger",
            explanation = "备份 V1 说明",
            pointKey = v1HiddenPointKey(),
            importedAt = BASE_TIME + 700L,
        )
        database.userContentDao().insertHiddenGrammarPoint(
            HiddenGrammarPointEntity(
                trackExternalUuid = SOURCE_SONG,
                lineKey = LINE_1,
                pointKey = v1HiddenPointKey(),
                createdAt = BASE_TIME + 710L,
                versionUuid = V1,
            ),
        )
        seedPack(
            database = database,
            trackExternalUuid = SOURCE_SONG,
            versionUuid = V2,
            lineKey = LINE_1,
            type = "collocation",
            quote = "linger",
            explanation = "备份 V2 说明",
            pointKey = v2HiddenPointKey(),
            importedAt = BASE_TIME + 720L,
        )
        database.userContentDao().insertHiddenGrammarPoint(
            HiddenGrammarPointEntity(
                trackExternalUuid = SOURCE_SONG,
                lineKey = LINE_1,
                pointKey = v2HiddenPointKey(),
                createdAt = BASE_TIME + 730L,
                versionUuid = V2,
            ),
        )
        database.userContentDao().insertHiddenGrammarPoint(
            HiddenGrammarPointEntity(
                trackExternalUuid = SHARED_SONG,
                lineKey = SHARED_LINE,
                pointKey = sharedUnboundPointKey(),
                createdAt = BASE_TIME + 740L,
                versionUuid = SHARED_V,
            ),
        )

        database.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "pkg-clip-live",
                trackId = trackId,
                sourceVersionUuid = V2,
                lyricLineId = v2LineId,
                lineKey = LINE_1,
                lineOrder = 1,
                contextText = "Every memory seems to linger",
                occurrenceId = v2OccurrenceId,
                utf16Start = 2,
                utf16End = 10,
                selectedText = "memory",
                name = "打包片段",
                startMs = 1_000L,
                endMs = 2_500L,
                source = "外部标注",
                estimated = true,
                createdAt = BASE_TIME + 800L,
            ),
        )
        database.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "pkg-clip-detached",
                trackId = trackId,
                sourceVersionUuid = "deleted-version-x",
                lyricLineId = null,
                lineKey = LINE_2,
                lineOrder = 2,
                contextText = "old context",
                occurrenceId = null,
                utf16Start = null,
                utf16End = null,
                selectedText = null,
                name = "已分离片段",
                source = "歌曲精听",
                estimated = false,
                startMs = 5_000L,
                endMs = 7_000L,
                createdAt = BASE_TIME + 850L,
            ),
        )
    }

    private suspend fun seedPack(
        database: LyricAutopsyDatabase,
        trackExternalUuid: String,
        versionUuid: String,
        lineKey: String,
        type: String,
        quote: String,
        explanation: String,
        pointKey: String,
        importedAt: Long,
    ) {
        val packId = database.grammarPackDao().insertPack(
            GrammarPackEntity(
                trackExternalUuid = trackExternalUuid,
                schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
                source = "external-llm-request",
                model = "fixture-model",
                promptVersion = "fixture-prompt",
                explanationLanguage = "zh",
                lyricsFingerprint = "lyrics-$versionUuid",
                trackFingerprint = "fp-$trackExternalUuid",
                primaryLanguage = "en",
                batchIndex = 1,
                batchTotal = 1,
                packGeneratedAt = importedAt - 10L,
                importedAt = importedAt,
                versionUuid = versionUuid,
            ),
        )
        val lineId = database.grammarPackDao().insertLine(
            GrammarPackLineEntity(
                packId = packId,
                lineKey = lineKey,
                lineOrder = 1,
                text = "Every memory seems to linger",
                textHash = "echo-hash",
                language = "en",
            ),
        )
        database.grammarPackDao().insertPoint(
            GrammarPackPointEntity(
                lineId = lineId,
                type = type,
                quote = quote,
                explanation = explanation,
                order = 1,
                pointKey = pointKey,
            ),
        )
    }

    private fun mergeV1Lines(trackId: Long, versionUuid: String): List<LyricLineEntity> = listOf(
        LyricLineEntity(
            trackId = trackId,
            versionUuid = versionUuid,
            lineOrder = 1,
            rawStartTimeMs = 1_000L,
            rawEndTimeMs = 4_000L,
            rawLineNumber = 1,
            rawText = "[00:01.00]Every memory seems to linger\t每一次回忆似乎都在徘徊",
            startTimeMs = 1_200L,
            endTimeMs = 4_000L,
            timingSource = "DERIVED",
            normalizedText = "Every memory seems to linger",
            language = "en",
            inlineTimingMs = "[1000,1200]",
            validityState = "VALID",
            lineKey = LINE_1,
            translationText = "每一次回忆似乎都在徘徊",
            translationRow = 1,
            inlineRangesJson = "[{\"utf16Start\":22,\"utf16End\":28,\"timeMs\":1200}]",
        ),
        LyricLineEntity(
            trackId = trackId,
            versionUuid = versionUuid,
            lineOrder = 2,
            rawStartTimeMs = 4_000L,
            rawEndTimeMs = null,
            rawLineNumber = 2,
            rawText = "[00:04.00]Second line\t第二行",
            startTimeMs = 4_500L,
            endTimeMs = 6_000L,
            timingSource = "RAW",
            normalizedText = "Second line",
            language = "en",
            inlineTimingMs = null,
            validityState = "VALID",
            lineKey = LINE_2,
            translationText = "第二行",
            translationRow = 2,
            inlineRangesJson = null,
        ),
    )

    private fun mergeV2Lines(trackId: Long, versionUuid: String): List<LyricLineEntity> = listOf(
        LyricLineEntity(
            trackId = trackId,
            versionUuid = versionUuid,
            lineOrder = 1,
            rawStartTimeMs = 1_200L,
            rawEndTimeMs = 4_500L,
            rawLineNumber = 1,
            rawText = "[00:01.20]Every memory seems to linger\tV2 译文",
            startTimeMs = 1_200L,
            endTimeMs = 4_500L,
            timingSource = "DERIVED",
            normalizedText = "Every memory seems to linger",
            language = "en",
            inlineTimingMs = "[1200,1400]",
            validityState = "VALID",
            lineKey = LINE_1,
            translationText = "V2 译文",
            translationRow = 1,
            inlineRangesJson = "[{\"utf16Start\":22,\"utf16End\":28,\"timeMs\":1500}]",
        ),
        LyricLineEntity(
            trackId = trackId,
            versionUuid = versionUuid,
            lineOrder = 2,
            rawStartTimeMs = 4_500L,
            rawEndTimeMs = null,
            rawLineNumber = 2,
            rawText = "[00:04.50]Second line\t第二行 V2",
            startTimeMs = 4_500L,
            endTimeMs = 6_200L,
            timingSource = "RAW",
            normalizedText = "Second line",
            language = "en",
            inlineTimingMs = null,
            validityState = "VALID",
            lineKey = LINE_2,
            translationText = "第二行 V2",
            translationRow = 2,
            inlineRangesJson = null,
        ),
    )

    private fun localExtraLines(trackId: Long): List<LyricLineEntity> = listOf(
        LyricLineEntity(
            trackId = trackId,
            versionUuid = LOCAL_EXTRA,
            lineOrder = 1,
            rawStartTimeMs = 500L,
            rawEndTimeMs = 1_500L,
            rawLineNumber = 1,
            rawText = "Local only line",
            startTimeMs = 500L,
            endTimeMs = 1_500L,
            timingSource = "RAW",
            normalizedText = "Local only line",
            language = "en",
            inlineTimingMs = null,
            validityState = "VALID",
            lineKey = EXTRA_LINE,
            translationText = null,
            translationRow = null,
            inlineRangesJson = null,
        ),
    )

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

    private suspend fun assemble(
        database: LyricAutopsyDatabase,
        policy: MigrationMediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
    ): MigrationPackageAssembly {
        val packager = MigrationAudioPackager(
            source = RoomMigrationAudioExportSource(database.migrationAudioExportDao()),
            reader = object : MigrationAudioReader {
                override fun displayName(locator: String): String? = "song.mp3"
                override fun byteSize(locator: String): Long? = AUDIO_BYTES.size.toLong()
                override fun open(locator: String): InputStream? = ByteArrayInputStream(AUDIO_BYTES)
            },
        )
        val assembler = MigrationPackageAssembler(
            tracks = RoomMigrationTrackExportSource(database.migrationTrackExportDao()),
            lexemes = RoomMigrationLexemeExportSource(database.migrationLexemeExportDao()),
            userContent = RoomMigrationUserContentExportSource(database.migrationUserContentExportDao()),
            review = RoomMigrationReviewExportSource(database.migrationReviewExportDao()),
            grammar = RoomMigrationGrammarExportSource(database.migrationGrammarExportDao()),
            audio = packager,
            appIdentity = MigrationAppIdentity("1.12.0-device", 1_120L),
            now = { BASE_TIME + 9_000L },
            practiceClips = RoomMigrationPracticeClipExportSource(
                database.migrationPracticeClipExportDao(),
            ),
        )
        val result = assembler.assemble(policy)
        val current = (result as? MigrationPackageAssemblyResult.Ready
            ?: throw AssertionError("export rejected: $result")).assembly
        // Ticket 21 bumps the current package to v3; this device suite keeps
        // exercising the v2 merge/replace restore path with the same content.
        return asLegacyV2(current)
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

    private fun semanticLibrarySnapshot(
        database: LyricAutopsyDatabase,
    ): Map<String, List<List<String?>>> {
        val db = database.openHelper.readableDatabase
        fun q(sql: String, vararg args: String): List<List<String?>> = queryRows(db, sql, *args)
        return linkedMapOf(
            "tracks" to q(
                "SELECT externalUuid, title, artist, durationMs, primaryLanguage, isMixedLanguage, " +
                    "sourceFingerprint, createdAt FROM tracks ORDER BY externalUuid",
            ),
            "media" to q(
                "SELECT t.externalUuid, ms.sourceKind, ms.locator, ms.healthState, " +
                    "ms.permissionState, ms.permissionDetail, ms.createdAt FROM media_sources ms " +
                    "JOIN tracks t ON t.id = ms.trackId ORDER BY t.externalUuid, ms.id",
            ),
            "versions" to q(
                "SELECT t.externalUuid, v.versionUuid, v.displayName, v.fileName, " +
                    "v.primaryLanguage, v.isMixedLanguage, v.splitRule, v.separator, " +
                    "v.contentFingerprint, v.createdAt FROM lyric_versions v " +
                    "JOIN tracks t ON t.id = v.trackId ORDER BY t.externalUuid, v.versionUuid",
            ),
            "sources" to q(
                "SELECT versionUuid, COALESCE(hex(CAST(sourceText AS BLOB)), '') " +
                    "FROM lyric_version_sources ORDER BY versionUuid",
            ),
            "states" to q(
                "SELECT t.externalUuid, s.activeVersionUuid, s.showTranslations " +
                    "FROM track_lyric_state s JOIN tracks t ON t.id = s.trackId ORDER BY t.externalUuid",
            ),
            "lines" to q(
                "SELECT t.externalUuid, ll.versionUuid, ll.lineKey, ll.lineOrder, " +
                    "ll.rawStartTimeMs, ll.rawEndTimeMs, ll.rawLineNumber, ll.rawText, " +
                    "ll.startTimeMs, ll.endTimeMs, ll.timingSource, ll.normalizedText, " +
                    "ll.language, ll.inlineTimingMs, ll.validityState, ll.translationText, " +
                    "ll.translationRow, ll.inlineRangesJson FROM lyric_lines ll " +
                    "JOIN tracks t ON t.id = ll.trackId " +
                    "ORDER BY t.externalUuid, ll.versionUuid, ll.lineOrder, ll.lineKey",
            ),
            "occurrences" to q(
                "SELECT t.externalUuid, ll.versionUuid, ll.lineKey, l.externalUuid, " +
                    "o.language, o.surface, o.utf16Start, o.utf16End, o.contextualMeaning, " +
                    "o.provenance, o.createdAt FROM occurrences o " +
                    "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
                    "JOIN tracks t ON t.id = ll.trackId JOIN lexemes l ON l.id = o.lexemeId " +
                    "ORDER BY t.externalUuid, ll.versionUuid, ll.lineKey, l.externalUuid, o.utf16Start",
            ),
            "lexemes" to q(
                "SELECT externalUuid, language, normalizedForm, displayForm, partOfSpeech, " +
                    "ipa, reading, baseMeaning, meaningSource, createdAt FROM lexemes " +
                    "ORDER BY externalUuid",
            ),
            "user_content" to q(
                "SELECT l.externalUuid, c.note, c.familiarity, c.hidden, c.updatedAt " +
                    "FROM user_lexeme_content c JOIN lexemes l ON l.id = c.lexemeId " +
                    "ORDER BY l.externalUuid",
            ),
            "tags" to q(
                "SELECT l.externalUuid, t.name FROM lexeme_tags lt " +
                    "JOIN lexemes l ON l.id = lt.lexemeId JOIN tags t ON t.tagId = lt.tagId " +
                    "ORDER BY l.externalUuid, t.name",
            ),
            "overrides" to q(
                "SELECT l.externalUuid, o.field, o.value, o.updatedAt FROM user_overrides o " +
                    "JOIN lexemes l ON l.id = o.lexemeId ORDER BY l.externalUuid, o.field",
            ),
            "review_states" to q(
                "SELECT l.externalUuid, s.lastRating, s.lastReviewedAt, s.dueAt, " +
                    "s.reviewCount, s.updatedAt FROM review_states s " +
                    "JOIN lexemes l ON l.id = s.lexemeId ORDER BY l.externalUuid",
            ),
            "review_events" to q(
                "SELECT l.externalUuid, e.externalUuid, e.initialRating, e.finalRating, " +
                    "e.wasRerated, e.detailOpened, e.occurredAt, e.responseTimeMs, " +
                    "e.schedulerVersion FROM review_events e " +
                    "JOIN lexemes l ON l.id = e.lexemeId ORDER BY l.externalUuid, e.externalUuid",
            ),
            "packs" to q(
                "SELECT trackExternalUuid, versionUuid, schemaVersion, source, model, " +
                    "promptVersion, explanationLanguage, lyricsFingerprint, trackFingerprint, " +
                    "primaryLanguage, batchIndex, batchTotal, packGeneratedAt, importedAt " +
                    "FROM grammar_packs ORDER BY trackExternalUuid, versionUuid",
            ),
            "pack_lines" to q(
                "SELECT gp.trackExternalUuid, gp.versionUuid, gpl.lineKey, gpl.lineOrder, " +
                    "gpl.text, gpl.textHash, gpl.language FROM grammar_pack_lines gpl " +
                    "JOIN grammar_packs gp ON gp.id = gpl.packId " +
                    "ORDER BY gp.trackExternalUuid, gp.versionUuid, gpl.lineKey",
            ),
            "pack_points" to q(
                "SELECT gp.trackExternalUuid, gp.versionUuid, gpl.lineKey, gpp.type, " +
                    "gpp.quote, gpp.explanation, gpp.`order`, gpp.pointKey " +
                    "FROM grammar_pack_points gpp JOIN grammar_pack_lines gpl ON gpl.id = gpp.lineId " +
                    "JOIN grammar_packs gp ON gp.id = gpl.packId " +
                    "ORDER BY gp.trackExternalUuid, gp.versionUuid, gpl.lineKey, gpp.pointKey",
            ),
            "hidden_markers" to q(
                "SELECT trackExternalUuid, versionUuid, lineKey, pointKey, createdAt " +
                    "FROM hidden_grammar_points ORDER BY trackExternalUuid, versionUuid, pointKey",
            ),
            "clips" to q(
                "SELECT c.externalUuid, t.externalUuid, c.sourceVersionUuid, c.lineKey, " +
                    "c.lineOrder, c.contextText, c.utf16Start, c.utf16End, c.selectedText, " +
                    "c.name, c.source, c.estimated, c.startMs, c.endMs, c.createdAt, " +
                    "CASE WHEN c.lyricLineId IS NULL THEN 'DETACHED' ELSE 'ATTACHED' END, " +
                    "ll.versionUuid, l.externalUuid, o.utf16Start FROM practice_clips c " +
                    "JOIN tracks t ON t.id = c.trackId " +
                    "LEFT JOIN lyric_lines ll ON ll.id = c.lyricLineId " +
                    "LEFT JOIN occurrences o ON o.id = c.occurrenceId " +
                    "LEFT JOIN lexemes l ON l.id = o.lexemeId ORDER BY c.externalUuid",
            ),
            "language_packs" to q(
                "SELECT language, version, sizeBytes, license, installationState, updatedAt " +
                    "FROM language_packs ORDER BY language",
            ),
        )
    }

    private fun rowCounts(database: LyricAutopsyDatabase): Map<String, Long> {
        val db = database.openHelper.readableDatabase
        return listOf(
            "tracks", "media_sources", "lyric_lines", "lexemes", "occurrences",
            "review_states", "review_events", "grammar_packs", "grammar_pack_lines",
            "grammar_pack_points", "user_lexeme_content", "tags", "lexeme_tags",
            "user_overrides", "hidden_grammar_points", "lyric_versions",
            "lyric_version_sources", "track_lyric_state", "practice_clips",
            "language_packs",
        ).associateWith { table ->
            db.query("SELECT COUNT(*) FROM $table", arrayOf<String>()).use { cursor ->
                cursor.moveToFirst()
                cursor.getLong(0)
            }
        }
    }

    private suspend fun rows(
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
        for (name in names) {
            cleanups += { deleteDatabase(name) }
        }
    }

    private fun deleteDatabase(name: String) {
        val path = context.getDatabasePath(name)
        path.delete()
        File(path.path + "-wal").delete()
        File(path.path + "-shm").delete()
        File(path.path + "-journal").delete()
    }

    private fun localHiddenPointKey(): String = grammarPointKey(LINE_1, "local", "mine", 1)
    private fun v1HiddenPointKey(): String = grammarPointKey(LINE_1, "tense", "linger", 1)
    private fun v2HiddenPointKey(): String = grammarPointKey(LINE_1, "collocation", "linger", 1)
    private fun sharedUnboundPointKey(): String = grammarPointKey(SHARED_LINE, "modal", "would", 1)

    private companion object {
        const val SOURCE_SONG = "merge-song"
        const val SHARED_SONG = "shared-song"
        const val V1 = "merge-v1"
        const val V2 = "merge-v2"
        const val LOCAL_EXTRA = "local-extra"
        const val SHARED_V = "shared-v1"
        const val LEXEME_UUID = "merge-lexeme"
        const val LINE_1 = "en|Every memory seems to linger|1"
        const val LINE_2 = "en|Second line|1"
        const val EXTRA_LINE = "en|Local only line|1"
        const val SHARED_LINE = "en|Linger once more|1"
        const val BASE_TIME = 1_700_000_000_000L
        const val V1_SOURCE =
            "[00:01.00]Every memory seems to linger\t每一次回忆似乎都在徘徊\r\n" +
                "[00:04.00]Second line\t第二行\r\n"
        const val V2_SOURCE =
            "[00:01.20]Every memory seems to linger\tV2 译文\n[00:04.50]Second line\t第二行 V2\n"
        const val SHARED_SOURCE = "[00:02.00]Linger once more\n"
        const val LOCAL_EXTRA_SOURCE = "Local only line\r\n"
        val AUDIO_BYTES = "merge packed audio bytes".toByteArray(Charsets.UTF_8)
    }
}
