package com.lyricautopsy.app.library

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.GrammarPackEntity
import com.lyricautopsy.app.data.GrammarPackLineEntity
import com.lyricautopsy.app.data.GrammarPackPointEntity
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeWrite
import com.lyricautopsy.app.data.LexemeWriteOutcome
import com.lyricautopsy.app.data.LexemeWriteRejectionReason
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.LyricVersionEntity
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_EXTERNAL
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_EXTERNAL
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.ReviewEventEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.grammar.GRAMMAR_PACK_SCHEMA_VERSION
import com.lyricautopsy.app.grammar.lyricsFingerprintOf
import com.lyricautopsy.app.review.ReviewRepositoryImpl
import com.lyricautopsy.app.search.SearchRepositoryImpl
import com.lyricautopsy.app.search.SearchResultKind
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 19 · S4.02–03, S4.09, S3.01, S3.05–06 · Stories 27–28, 39–44, 47
 * · Database §§5–6, 8.
 *
 * Real Room v14: the guarded switch transaction activates exactly an owned
 * target with the expected current selection, projects both language fields in
 * the same transaction, rolls back on failure, and survives close/reopen. A
 * seeded equal-key A → B → A exercise through the management source proves one
 * consistent active version across detail reads, library, search, review
 * contexts, Lexeme contexts, grammar/hidden hints and saved clips without
 * creating ratings or cross-version Occurrences.
 */
@RunWith(AndroidJUnit4::class)
class LyricVersionSwitchSourceDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val opened = mutableListOf<LyricAutopsyDatabase>()
    private val files = mutableListOf<String>()

    @After
    fun tearDown() {
        opened.forEach { runCatching { it.close() } }
        files.forEach { name ->
            context.deleteDatabase(name)
            val path = context.getDatabasePath(name)
            File(path.path + "-wal").delete()
            File(path.path + "-shm").delete()
        }
    }

    private fun openDatabase(name: String): LyricAutopsyDatabase =
        Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()
            .also { opened += it }

    private fun newFileDatabaseName(): String =
        "ticket19-switch-${UUID.randomUUID()}.db".also { files += it }

    private suspend fun insertSong(
        database: LyricAutopsyDatabase,
        externalUuid: String,
        title: String,
        primaryLanguage: String? = "en",
        isMixedLanguage: Boolean = false,
        durationMs: Long = 20_000L,
        createdAt: Long = 1_700_000_000_000L,
    ): Long = database.trackDao().insertTrack(
        TrackEntity(
            externalUuid = externalUuid,
            title = title,
            artist = "Fixture Artist",
            durationMs = durationMs,
            primaryLanguage = primaryLanguage,
            isMixedLanguage = isMixedLanguage,
            sourceFingerprint = "fingerprint-$externalUuid",
            createdAt = createdAt,
        ),
    )

    private suspend fun insertVersion(
        database: LyricAutopsyDatabase,
        trackId: Long,
        versionUuid: String,
        displayName: String,
        fileName: String?,
        createdAt: Long,
        primaryLanguage: String? = "en",
        isMixedLanguage: Boolean = false,
    ) {
        database.trackDao().insertLyricVersion(
            LyricVersionEntity(
                versionUuid = versionUuid,
                trackId = trackId,
                displayName = displayName,
                fileName = fileName,
                primaryLanguage = primaryLanguage,
                isMixedLanguage = isMixedLanguage,
                splitRule = LYRIC_SPLIT_RULE_NONE,
                separator = null,
                contentFingerprint = null,
                createdAt = createdAt,
            ),
        )
    }

    private fun line(
        versionUuid: String,
        key: String,
        order: Int,
        text: String,
        startMs: Long,
        language: String,
        translation: String? = null,
    ) = LyricLineEntity(
        trackId = 0L,
        versionUuid = versionUuid,
        lineOrder = order,
        rawStartTimeMs = startMs,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[$startMs]$text",
        startTimeMs = startMs,
        endTimeMs = startMs + 2_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = language,
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = key,
        translationText = translation,
        translationRow = if (translation != null) order else null,
    )

    private fun lexeme(language: String, form: String) = LexemeEntity(
        externalUuid = "lexeme-$language-$form-${UUID.randomUUID()}",
        language = language,
        normalizedForm = form,
        displayForm = form,
        partOfSpeech = "noun",
        ipa = null,
        baseMeaning = null,
        meaningSource = null,
        createdAt = 1_700_000_000_000L,
    )

    private fun write(
        lexeme: LexemeEntity,
        lineId: Long,
        start: Int = 0,
    ) = LexemeWrite(
        lexeme = lexeme,
        occurrences = listOf(
            OccurrenceEntity(
                lexemeId = 0L,
                lyricLineId = lineId,
                language = lexeme.language,
                surface = lexeme.normalizedForm,
                utf16Start = start,
                utf16End = start + lexeme.normalizedForm.length,
                contextualMeaning = null,
                provenance = null,
                createdAt = 1_700_000_000_000L,
            ),
        ),
    )

    private data class GuardFixture(
        val song: Long,
        val songExternal: String,
        val otherSong: Long,
        val otherExternal: String,
    )

    private suspend fun seedThreeVersionSong(
        database: LyricAutopsyDatabase,
    ): GuardFixture {
        val stamp = System.nanoTime()
        val externalUuid = "ticket19-guard-$stamp"
        val song = insertSong(database, externalUuid, "切换守卫", primaryLanguage = "en")
        insertVersion(
            database, song, "v-a", "原版.lrc", "a.lrc", createdAt = 1_000L,
            primaryLanguage = "en", isMixedLanguage = false,
        )
        insertVersion(
            database, song, "v-b", "校订版.lrc", "b.lrc", createdAt = 3_000L,
            primaryLanguage = "ja", isMixedLanguage = true,
        )
        insertVersion(
            database, song, "v-c", "第三版.lrc", "c.lrc", createdAt = 2_000L,
            primaryLanguage = "fr", isMixedLanguage = false,
        )
        assertEquals(1, database.trackLyricStateDao().activate(song, externalUuid, "v-a"))
        database.trackDao().insertLyricLinesForVersion(
            song, "v-a", listOf(line("v-a", "key-1", 1, "A first", 1_000L, "en", "甲一")),
        )
        database.trackDao().insertLyricLinesForVersion(
            song, "v-b", listOf(line("v-b", "key-1", 1, "B first", 2_000L, "ja", "乙一")),
        )
        database.trackDao().insertLyricLinesForVersion(
            song, "v-c", listOf(line("v-c", "key-1", 1, "C first", 3_000L, "fr", null)),
        )
        database.lyricVersionSourceDao().saveSource("v-a", "[1000]A first\n")
        database.lyricVersionSourceDao().saveSource("v-b", "[2000]B first\n")
        database.lyricVersionSourceDao().saveSource("v-c", "[3000]C first\n")
        val otherExternal = "ticket19-other-$stamp"
        val otherSong = insertSong(
            database, otherExternal, "另一首", primaryLanguage = "de", isMixedLanguage = false,
        )
        insertVersion(
            database, otherSong, "v-other", "other.lrc", "other.lrc", createdAt = 5_000L,
            primaryLanguage = "de", isMixedLanguage = true,
        )
        database.trackDao().insertLyricLinesForVersion(
            otherSong, "v-other", listOf(line("v-other", "key-1", 1, "Andere", 4_000L, "de")),
        )
        database.lyricVersionSourceDao().saveSource("v-other", "[4000]Andere\n")
        // Language visibility is a Song preference and must never be rewritten.
        assertEquals(1, database.trackLyricStateDao().setShowTranslations(song, false))
        return GuardFixture(song, externalUuid, otherSong, otherExternal)
    }

    private suspend fun fullSnapshot(
        database: LyricAutopsyDatabase,
        fixture: GuardFixture,
    ): List<Any?> = listOf(
        database.trackDao().findByExternalUuid(fixture.songExternal),
        database.trackDao().findByExternalUuid(fixture.otherExternal),
        database.trackLyricStateDao().stateFor(fixture.song),
        database.trackLyricStateDao().stateFor(fixture.otherSong),
        database.lyricVersionDao().versionsForTrack(fixture.song),
        database.lyricVersionDao().versionsForTrack(fixture.otherSong),
        database.lexemeDao().lyricLinesForVersion(fixture.song, "v-a"),
        database.lexemeDao().lyricLinesForVersion(fixture.song, "v-b"),
        database.lexemeDao().lyricLinesForVersion(fixture.song, "v-c"),
        database.lexemeDao().lyricLinesForVersion(fixture.otherSong, "v-other"),
        database.lyricVersionSourceDao().sourceFor("v-a"),
        database.lyricVersionSourceDao().sourceFor("v-b"),
        database.lyricVersionSourceDao().sourceFor("v-c"),
        database.lyricVersionSourceDao().sourceFor("v-other"),
        database.trackDao().mediaSourcesForTrack(fixture.song),
    )

    /** Everything a switch must never rewrite: versions, sources, lines, other Song, media. */
    private suspend fun immutableSnapshot(
        database: LyricAutopsyDatabase,
        fixture: GuardFixture,
    ): List<Any?> = fullSnapshot(database, fixture).filterIndexed { index, _ ->
        index != 0 && index != 2
    }

    @Test
    fun guardedSwitchProjectsBothLanguageFieldsAtomicallyAndSurvivesReopen() = runBlocking {
        val dbName = newFileDatabaseName()
        var database = openDatabase(dbName)
        val fixture = seedThreeVersionSong(database)
        val song = fixture.song
        val source = RoomLyricVersionManagementSource(
            database.lyricVersionDao(),
            database.trackLyricStateDao(),
        )
        val beforeAll = fullSnapshot(database, fixture)
        val beforeImmutable = immutableSnapshot(database, fixture)

        // Re-selecting the already active version writes nothing.
        assertEquals(
            LyricVersionSwitchOutcome.Unchanged("v-a", "原版.lrc"),
            source.switchVersion(song, "v-a", "v-a"),
        )
        assertEquals(beforeAll, fullSnapshot(database, fixture))

        // Stale expected selection: target B has different language fields, but
        // neither state nor either language projection field may change.
        assertEquals(
            LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_STALE_ERROR),
            source.switchVersion(song, "v-b", "v-b"),
        )
        assertEquals(
            LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_STALE_ERROR),
            source.switchVersion(song, "ghost", "v-b"),
        )
        assertEquals(beforeAll, fullSnapshot(database, fixture))
        val stillEn = database.trackDao().findByExternalUuid(fixture.songExternal)!!
        assertEquals("en", stillEn.primaryLanguage)
        assertFalse(stillEn.isMixedLanguage)

        // Foreign, wrong-owner and blank targets are rejected without writes.
        assertEquals(
            LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_MISSING_ERROR),
            source.switchVersion(song, "v-a", "v-other"),
        )
        assertEquals(
            LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_MISSING_ERROR),
            source.switchVersion(
                fixture.otherSong, fixture.otherExternal, "v-b",
            ),
        )
        assertEquals(
            LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_MISSING_ERROR),
            source.switchVersion(0L, "v-a", "v-b"),
        )
        assertEquals(
            LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_MISSING_ERROR),
            source.switchVersion(song, "v-a", "   "),
        )
        assertEquals(beforeAll, fullSnapshot(database, fixture))

        // Committed switch: state, both language fields and visibility together.
        assertEquals(
            LyricVersionSwitchOutcome.Switched("v-b", "校订版.lrc"),
            source.switchVersion(song, "v-a", "v-b"),
        )
        val afterB = database.trackDao().findByExternalUuid(fixture.songExternal)!!
        assertEquals("ja", afterB.primaryLanguage)
        assertTrue(afterB.isMixedLanguage)
        val stateB = database.trackLyricStateDao().stateFor(song)!!
        assertEquals("v-b", stateB.activeVersionUuid)
        assertFalse(stateB.showTranslations)
        assertEquals(beforeImmutable, immutableSnapshot(database, fixture))

        // Reusing the old expected selection is now stale and cannot write.
        assertEquals(
            LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_STALE_ERROR),
            source.switchVersion(song, "v-a", "v-b"),
        )
        assertEquals(beforeImmutable, immutableSnapshot(database, fixture))
        assertEquals("v-b", database.trackLyricStateDao().stateFor(song)?.activeVersionUuid)

        // Switch back to A: language projection follows in the same transaction.
        assertEquals(
            LyricVersionSwitchOutcome.Switched("v-a", "原版.lrc"),
            source.switchVersion(song, "v-b", "v-a"),
        )
        assertEquals(beforeAll, fullSnapshot(database, fixture))

        // Close and reopen the file: active selection, projection and preference persist.
        database.close()
        database = openDatabase(dbName)
        assertEquals("v-a", database.trackLyricStateDao().stateFor(song)?.activeVersionUuid)
        assertFalse(database.trackLyricStateDao().stateFor(song)!!.showTranslations)
        val reopenedSource = RoomLyricVersionManagementSource(
            database.lyricVersionDao(),
            database.trackLyricStateDao(),
        )
        assertEquals(
            LyricVersionSwitchOutcome.Switched("v-b", "校订版.lrc"),
            reopenedSource.switchVersion(song, "v-a", "v-b"),
        )
        val reopenedB = database.trackDao().findByExternalUuid(fixture.songExternal)!!
        assertEquals("ja", reopenedB.primaryLanguage)
        assertTrue(reopenedB.isMixedLanguage)
        database.close()
        database = openDatabase(dbName)
        assertEquals("v-b", database.trackLyricStateDao().stateFor(song)?.activeVersionUuid)
        val persisted = database.trackDao().findByExternalUuid(fixture.songExternal)!!
        assertEquals("ja", persisted.primaryLanguage)
        assertTrue(persisted.isMixedLanguage)
        assertEquals(beforeImmutable, immutableSnapshot(database, fixture))
    }

    @Test
    fun committedSwitchWritesStateOnceAndProjectsLanguageOnceInSameTransaction() = runBlocking {
        val database = openDatabase(newFileDatabaseName())
        val fixture = seedThreeVersionSong(database)
        val source = RoomLyricVersionManagementSource(
            database.lyricVersionDao(),
            database.trackLyricStateDao(),
        )
        val writable = database.openHelper.writableDatabase
        writable.execSQL(
            "CREATE TABLE ticket19_writes (kind TEXT PRIMARY KEY, n INTEGER NOT NULL)",
        )
        writable.execSQL(
            "INSERT INTO ticket19_writes VALUES ('state', 0), ('language', 0)",
        )
        // Count every row the committed switch touches: exactly one guarded
        // state update and one language projection, both inside one transaction.
        writable.execSQL(
            "CREATE TRIGGER count_ticket19_state AFTER UPDATE ON track_lyric_state " +
                "WHEN NEW.trackId = ${fixture.song} " +
                "BEGIN UPDATE ticket19_writes SET n = n + 1 WHERE kind = 'state'; END",
        )
        writable.execSQL(
            "CREATE TRIGGER count_ticket19_language " +
                "AFTER UPDATE OF primaryLanguage, isMixedLanguage ON tracks " +
                "WHEN NEW.id = ${fixture.song} " +
                "BEGIN UPDATE ticket19_writes SET n = n + 1 WHERE kind = 'language'; END",
        )
        suspend fun counts(): Map<String, Int> {
            val result = mutableMapOf<String, Int>()
            database.openHelper.readableDatabase
                .query("SELECT kind, n FROM ticket19_writes")
                .use { cursor ->
                    while (cursor.moveToNext()) {
                        result[cursor.getString(0)] = cursor.getInt(1)
                    }
                }
            return result
        }

        assertEquals(
            LyricVersionSwitchOutcome.Switched("v-b", "校订版.lrc"),
            source.switchVersion(fixture.song, "v-a", "v-b"),
        )
        assertEquals(mapOf("language" to 1, "state" to 1), counts())

        // Stale, unchanged and foreign selections write neither row.
        assertEquals(
            LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_STALE_ERROR),
            source.switchVersion(fixture.song, "v-a", "v-b"),
        )
        assertEquals(
            LyricVersionSwitchOutcome.Unchanged("v-b", "校订版.lrc"),
            source.switchVersion(fixture.song, "v-b", "v-b"),
        )
        assertEquals(
            LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_MISSING_ERROR),
            source.switchVersion(fixture.song, "v-b", "v-other"),
        )
        assertEquals(mapOf("language" to 1, "state" to 1), counts())

        // Switching back is again exactly one update per table.
        assertEquals(
            LyricVersionSwitchOutcome.Switched("v-a", "原版.lrc"),
            source.switchVersion(fixture.song, "v-b", "v-a"),
        )
        assertEquals(mapOf("language" to 2, "state" to 2), counts())
    }

    @Test
    fun failedProjectionAndZeroRowUpdateRollBackActivationAndLanguage() = runBlocking {
        val database = openDatabase(newFileDatabaseName())
        val external = "ticket19-rollback-${System.nanoTime()}"
        val song = insertSong(database, external, "回滚", primaryLanguage = "en")
        insertVersion(database, song, "v-a", "原版.lrc", "a.lrc", 1_000L, "en", false)
        insertVersion(database, song, "v-b", "校订版.lrc", "b.lrc", 2_000L, "ja", true)
        assertEquals(1, database.trackLyricStateDao().activate(song, external, "v-a"))
        database.trackDao().insertLyricLinesForVersion(
            song, "v-a", listOf(line("v-a", "key-1", 1, "A first", 1_000L, "en")),
        )
        database.trackDao().insertLyricLinesForVersion(
            song, "v-b", listOf(line("v-b", "key-1", 1, "B first", 2_000L, "ja")),
        )
        val source = RoomLyricVersionManagementSource(
            database.lyricVersionDao(),
            database.trackLyricStateDao(),
        )

        // Switch to B normally, then make the next language projection (back to
        // English) abort. The whole transaction must roll back.
        assertEquals(
            LyricVersionSwitchOutcome.Switched("v-b", "校订版.lrc"),
            source.switchVersion(song, "v-a", "v-b"),
        )
        val linesABefore = database.lexemeDao().lyricLinesForVersion(song, "v-a")
        val linesBBefore = database.lexemeDao().lyricLinesForVersion(song, "v-b")
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_ticket19_projection BEFORE UPDATE OF primaryLanguage ON tracks " +
                "WHEN NEW.id = $song AND NEW.primaryLanguage = 'en' " +
                "BEGIN SELECT RAISE(ABORT, 'injected projection failure'); END",
        )
        val thrown = runCatching { source.switchVersion(song, "v-b", "v-a") }.exceptionOrNull()
        assertTrue("expected injected failure, got $thrown", thrown != null)
        assertEquals("v-b", database.trackLyricStateDao().stateFor(song)?.activeVersionUuid)
        val rolledBack = database.trackDao().findByExternalUuid(external)!!
        assertEquals("ja", rolledBack.primaryLanguage)
        assertTrue(rolledBack.isMixedLanguage)
        assertEquals(linesABefore, database.lexemeDao().lyricLinesForVersion(song, "v-a"))
        assertEquals(linesBBefore, database.lexemeDao().lyricLinesForVersion(song, "v-b"))
        database.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_ticket19_projection")

        // Retry succeeds and projects both fields.
        assertEquals(
            LyricVersionSwitchOutcome.Switched("v-a", "原版.lrc"),
            source.switchVersion(song, "v-b", "v-a"),
        )
        assertEquals("en", database.trackDao().findByExternalUuid(external)!!.primaryLanguage)
        assertFalse(database.trackDao().findByExternalUuid(external)!!.isMixedLanguage)

        // Zero affected state rows: the guard must stop before projecting the
        // target's language (ja / mixed) into the Song.
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER ignore_ticket19_state BEFORE UPDATE ON track_lyric_state " +
                "WHEN OLD.trackId = $song AND NEW.activeVersionUuid = 'v-b' " +
                "BEGIN SELECT RAISE(IGNORE); END",
        )
        assertEquals(
            LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_STALE_ERROR),
            source.switchVersion(song, "v-a", "v-b"),
        )
        assertEquals("v-a", database.trackLyricStateDao().stateFor(song)?.activeVersionUuid)
        val afterZeroRow = database.trackDao().findByExternalUuid(external)!!
        assertEquals("en", afterZeroRow.primaryLanguage)
        assertFalse(afterZeroRow.isMixedLanguage)
        database.openHelper.writableDatabase.execSQL("DROP TRIGGER ignore_ticket19_state")

        assertEquals(
            LyricVersionSwitchOutcome.Switched("v-b", "校订版.lrc"),
            source.switchVersion(song, "v-a", "v-b"),
        )
        assertEquals("ja", database.trackDao().findByExternalUuid(external)!!.primaryLanguage)
        assertTrue(database.trackDao().findByExternalUuid(external)!!.isMixedLanguage)
        assertEquals("v-b", database.trackLyricStateDao().stateFor(song)?.activeVersionUuid)
    }

    @Test
    fun managementSwitchRejectsStaleExtractionAndExternalAnnotationApply() = runBlocking {
        val database = openDatabase(newFileDatabaseName())
        val external = "ticket19-race-${System.nanoTime()}"
        val songText = "go go home"
        val song = insertSong(database, external, "竞态", primaryLanguage = "en")
        insertVersion(database, song, "v-a", "原版.lrc", "a.lrc", 1_000L, "en", false)
        insertVersion(database, song, "v-b", "校订版.lrc", "b.lrc", 2_000L, "en", false)
        assertEquals(1, database.trackLyricStateDao().activate(song, external, "v-a"))
        fun raceLine(version: String) = LyricLineEntity(
            trackId = 0L,
            versionUuid = version,
            lineOrder = 1,
            rawStartTimeMs = 2_000L,
            rawEndTimeMs = 5_000L,
            rawLineNumber = 1,
            rawText = "[2000]$songText",
            startTimeMs = 2_000L,
            endTimeMs = 5_000L,
            timingSource = LyricTimingSource.DERIVED.storageKey,
            normalizedText = songText,
            language = "en",
            inlineTimingMs = null,
            validityState = LyricLineValidityState.VALID.storageKey,
            lineKey = "en|go go home|1",
        )
        database.trackDao().insertLyricLinesForVersion(song, "v-a", listOf(raceLine("v-a")))
        database.trackDao().insertLyricLinesForVersion(song, "v-b", listOf(raceLine("v-b")))
        database.trackDao().insertMediaSource(
            MediaSourceEntity(
                trackId = song,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://ticket19/race",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "GRANTED",
                permissionDetail = null,
                createdAt = 0L,
                recordingRevision = 3,
            ),
        )
        val linesA = database.lexemeDao().lyricLinesForVersion(song, "v-a")
        val linesB = database.lexemeDao().lyricLinesForVersion(song, "v-b")
        fun clipFor(version: String, line: LyricLineEntity) = PracticeClipEntity(
            externalUuid = "race-clip-${UUID.randomUUID()}",
            trackId = song,
            sourceVersionUuid = version,
            lyricLineId = line.lyricLineId,
            lineKey = line.lineKey,
            lineOrder = line.lineOrder,
            contextText = songText,
            occurrenceId = null,
            utf16Start = 6,
            utf16End = 10,
            selectedText = "home",
            name = "home",
            startMs = 2_600L,
            endMs = 3_000L,
            source = PRACTICE_CLIP_SOURCE_EXTERNAL,
            estimated = false,
            createdAt = 1_700_000_000_000L,
        )
        val targetA = ExternalAnnotationTarget(song, "v-a", 3, 20_000L)
        val targetB = ExternalAnnotationTarget(song, "v-b", 3, 20_000L)
        val guard = RoomExternalAnnotationApplyGuard(database)
        val source = RoomLyricVersionManagementSource(
            database.lyricVersionDao(),
            database.trackLyricStateDao(),
        )

        // A pending response captured while A was active races the switch.
        assertEquals(
            LyricVersionSwitchOutcome.Switched("v-b", "校订版.lrc"),
            source.switchVersion(song, "v-a", "v-b"),
        )
        val staleApply = guard.apply(listOf(clipFor("v-a", linesA.single())), targetA, linesA)
        assertTrue(
            "stale external annotation response must be rejected, got $staleApply",
            staleApply is ExternalAnnotationApplyResult.Rejected,
        )
        assertTrue(database.practiceClipDao().observeTrackClips(song).first().isEmpty())

        // A late extraction write for the superseded A is rejected as well and
        // creates neither Lexeme nor Occurrence rows.
        val lateLexeme = lexeme("en", "home")
        assertEquals(
            LexemeWriteOutcome.Rejected(LexemeWriteRejectionReason.VERSION_NOT_ACTIVE),
            database.lexemeDao().upsertLexemesForVersion(
                song, "v-a", listOf(write(lateLexeme, linesA.single().lyricLineId, start = 6)),
            ),
        )
        assertTrue(database.lexemeDao().lexemes().isEmpty())
        assertTrue(database.lexemeDao().occurrences().isEmpty())

        // Responses that captured the newly active B land normally.
        assertEquals(
            LexemeWriteOutcome.Written(1),
            database.lexemeDao().upsertLexemesForVersion(
                song, "v-b", listOf(write(lateLexeme, linesB.single().lyricLineId, start = 6)),
            ),
        )
        val freshClip = clipFor("v-b", linesB.single())
        assertEquals(
            ExternalAnnotationApplyResult.Applied,
            guard.apply(listOf(freshClip), targetB, linesB),
        )
        val stored = database.practiceClipDao().observeTrackClips(song).first()
        assertEquals(1, stored.size)
        assertEquals("v-b", stored.single().sourceVersionUuid)
        assertEquals(linesB.single().lyricLineId, stored.single().lyricLineId)
        assertEquals(1, database.lexemeDao().occurrences().size)
        assertEquals(linesB.single().lyricLineId, database.lexemeDao().occurrences().single().lyricLineId)
    }

    private suspend fun seedPack(
        database: LyricAutopsyDatabase,
        externalUuid: String,
        versionUuid: String,
        line: LyricLineEntity,
        label: String,
        quote: String,
        explanation: String,
        pointKey: String,
    ): Long {
        val allLines = database.lexemeDao().lyricLinesForVersion(line.trackId, versionUuid)
        val packId = database.grammarPackDao().insertPack(
            GrammarPackEntity(
                trackExternalUuid = externalUuid,
                schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
                source = "fixture-$label",
                model = "fixture-model",
                promptVersion = "grammar-request-v3",
                explanationLanguage = "zh",
                lyricsFingerprint = lyricsFingerprintOf(allLines),
                trackFingerprint = "fingerprint-$externalUuid",
                primaryLanguage = line.language,
                batchIndex = 1,
                batchTotal = 1,
                packGeneratedAt = 1_700_000_000_000L,
                importedAt = 1_700_000_100_000L,
                versionUuid = versionUuid,
            ),
        )
        val packLineId = database.grammarPackDao().insertLine(
            GrammarPackLineEntity(
                packId = packId,
                lineKey = line.lineKey,
                lineOrder = line.lineOrder,
                text = line.normalizedText,
                textHash = "hash-$label-${line.lineKey}",
                language = line.language,
            ),
        )
        database.grammarPackDao().insertPoint(
            GrammarPackPointEntity(
                lineId = packLineId,
                type = "collocation",
                quote = quote,
                explanation = explanation,
                order = 1,
                pointKey = pointKey,
            ),
        )
        val userContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
        userContent.setGrammarPointHidden(
            trackExternalUuid = externalUuid,
            versionUuid = versionUuid,
            lineKey = line.lineKey,
            pointKey = pointKey,
            hidden = true,
        )
        return packId
    }

    private data class ConsistencyFixture(
        val song: Long,
        val external: String,
        val linesA: List<LyricLineEntity>,
        val linesB: List<LyricLineEntity>,
        val lexemeAId: Long,
        val lexemeBId: Long,
        val packAId: Long,
        val packBId: Long,
        val clipId: Long,
        val clip: PracticeClipEntity,
        val source: RoomLyricVersionManagementSource,
        val occurrencesBefore: List<OccurrenceEntity>,
        val reviewStatesBefore: List<ReviewStateEntity>,
        val reviewEventsBefore: List<ReviewEventEntity>,
        val clipsBefore: List<PracticeClipEntity>,
        val versionsBefore: List<LyricVersionEntity>,
        val sourcesBefore: List<String?>,
    )

    private suspend fun seedConsistencySong(database: LyricAutopsyDatabase): ConsistencyFixture {
        val external = "ticket19-consistency-${System.nanoTime()}"
        val song = insertSong(database, external, "晚风", primaryLanguage = "en")
        insertVersion(
            database, song, "v-a", "原版.lrc", "a.lrc", createdAt = 1_000L,
            primaryLanguage = "en", isMixedLanguage = false,
        )
        insertVersion(
            database, song, "v-b", "校订版.lrc", "b.lrc", createdAt = 2_000L,
            primaryLanguage = "ja", isMixedLanguage = true,
        )
        assertEquals(1, database.trackLyricStateDao().activate(song, external, "v-a"))
        // Equal line keys across both versions; distinct originals, translations and timings.
        database.trackDao().insertLyricLinesForVersion(
            song, "v-a",
            listOf(
                line("v-a", "key-1", 1, "Hold me close", 1_000L, "en", "抱紧我"),
                line("v-a", "key-2", 2, "Never let go", 5_000L, "en", "别放手"),
                line("v-a", "key-3", 3, "In the dark", 9_000L, "en", "黑暗中"),
            ),
        )
        database.trackDao().insertLyricLinesForVersion(
            song, "v-b",
            listOf(
                line("v-b", "key-1", 1, "抱きしめて", 2_000L, "ja", "Hold me close"),
                line("v-b", "key-2", 2, "別れて", 3_000L, "ja", "Never let go"),
                line("v-b", "key-3", 3, "暗中", 7_000L, "ja", "In the dark"),
            ),
        )
        database.lyricVersionSourceDao().saveSource("v-a", "[1000]Hold me close\n[5000]Never let go\n[9000]In the dark\n")
        database.lyricVersionSourceDao().saveSource("v-b", "[2000]抱きしめて\n[3000]別れて\n[7000]暗中\n")
        assertEquals(1, database.trackLyricStateDao().setShowTranslations(song, false))
        val linesA = database.lexemeDao().lyricLinesForVersion(song, "v-a")
        val linesB = database.lexemeDao().lyricLinesForVersion(song, "v-b")
        assertEquals(listOf("key-1", "key-2", "key-3"), linesA.map { it.lineKey })
        assertEquals(listOf("key-1", "key-2", "key-3"), linesB.map { it.lineKey })
        return ConsistencyFixture(
            song = song,
            external = external,
            linesA = linesA,
            linesB = linesB,
            lexemeAId = 0L,
            lexemeBId = 0L,
            packAId = 0L,
            packBId = 0L,
            clipId = 0L,
            clip = PracticeClipEntity(
                externalUuid = "placeholder",
                trackId = song,
                lyricLineId = null,
                lineKey = "key-2",
                lineOrder = 2,
                contextText = "Never let go",
                occurrenceId = null,
                utf16Start = 10,
                utf16End = 12,
                selectedText = "go",
                name = "go",
                startMs = 5_800L,
                endMs = 6_000L,
                source = PRACTICE_CLIP_SOURCE_EXTERNAL,
                estimated = false,
                createdAt = 1_700_000_000_000L,
            ),
            source = RoomLyricVersionManagementSource(
                database.lyricVersionDao(),
                database.trackLyricStateDao(),
            ),
            occurrencesBefore = emptyList(),
            reviewStatesBefore = emptyList(),
            reviewEventsBefore = emptyList(),
            clipsBefore = emptyList(),
            versionsBefore = emptyList(),
            sourcesBefore = emptyList(),
        )
    }

    private suspend fun seedConsistencyRecords(
        database: LyricAutopsyDatabase,
        base: ConsistencyFixture,
    ): ConsistencyFixture {
        val song = base.song
        val external = base.external
        val linesA = base.linesA
        val linesB = base.linesB
        val lexemeDao = database.lexemeDao()
        val lexemeA = lexeme("en", "Never")
        assertEquals(
            LexemeWriteOutcome.Written(1),
            lexemeDao.upsertLexemesForVersion(
                song, "v-a", listOf(write(lexemeA, linesA[1].lyricLineId)),
            ),
        )
        val lexemeAStored = requireNotNull(lexemeDao.findLexeme("en", "Never"))
        val packAId = seedPack(
            database, external, "v-a", linesA[1], "A", "let go", "放手", "pt-a",
        )
        val clip = base.clip.copy(
            externalUuid = "clip-ticket19-${UUID.randomUUID()}",
            sourceVersionUuid = "v-a",
            lyricLineId = linesA[1].lyricLineId,
            lineKey = linesA[1].lineKey,
            lineOrder = linesA[1].lineOrder,
        )
        val clipId = database.practiceClipDao().insert(clip)

        // First management switch A → B, then seed B's own learning records
        // while B is active (the place extraction would write after commit).
        assertEquals(
            LyricVersionSwitchOutcome.Switched("v-b", "校订版.lrc"),
            base.source.switchVersion(song, "v-a", "v-b"),
        )
        val lexemeB = lexeme("ja", "残る")
        assertEquals(
            LexemeWriteOutcome.Written(1),
            lexemeDao.upsertLexemesForVersion(
                song, "v-b", listOf(write(lexemeB, linesB[1].lyricLineId, start = 1)),
            ),
        )
        val lexemeBStored = requireNotNull(lexemeDao.findLexeme("ja", "残る"))
        val packBId = seedPack(
            database, external, "v-b", linesB[1], "B", "別れて", "分别", "pt-b",
        )
        return base.copy(
            lexemeAId = lexemeAStored.lexemeId,
            lexemeBId = lexemeBStored.lexemeId,
            packAId = packAId,
            packBId = packBId,
            clipId = clipId,
            clip = clip,
        )
    }

    private suspend fun switchConsistencyToB(database: LyricAutopsyDatabase, fixture: ConsistencyFixture): ConsistencyFixture {
        val source = fixture.source
        val song = fixture.song
        val sourceDao = database.lyricVersionSourceDao()
        // A → B → A → B through the management source.
        assertEquals(
            LyricVersionSwitchOutcome.Switched("v-a", "原版.lrc"),
            source.switchVersion(song, "v-b", "v-a"),
        )
        assertEquals(
            listOf("Hold me close", "Never let go", "In the dark"),
            database.trackDao().observeLyricLines(song).first().map { it.normalizedText },
        )
        val before = fixture.copy(
            occurrencesBefore = database.lexemeDao().occurrences().sortedBy { it.occurrenceId },
            reviewStatesBefore = database.reviewStateDao().states(),
            reviewEventsBefore = database.reviewEventDao().events(),
            clipsBefore = database.practiceClipDao().observeTrackClips(song).first(),
            versionsBefore = database.lyricVersionDao().versionsForTrack(song),
            sourcesBefore = listOf("v-a", "v-b").map { sourceDao.sourceFor(it) },
        )
        assertEquals(
            LyricVersionSwitchOutcome.Switched("v-b", "校订版.lrc"),
            source.switchVersion(song, "v-a", "v-b"),
        )
        return before
    }

    private suspend fun assertConsistentB(
        database: LyricAutopsyDatabase,
        fixture: ConsistencyFixture,
    ) {
        val song = fixture.song
        val external = fixture.external
        val linesA = fixture.linesA
        val linesB = fixture.linesB
        val lexemeDao = database.lexemeDao()
        // --- One active version across every read path (B) ---
        assertEquals("v-b", database.trackLyricStateDao().stateFor(song)?.activeVersionUuid)
        assertFalse(database.trackLyricStateDao().stateFor(song)!!.showTranslations)
        val library = database.trackDao().observeLibrary().first().single { it.trackId == song }
        assertEquals("v-b", library.activeVersionUuid)
        assertEquals("ja", library.primaryLanguage)
        assertTrue(library.isMixedLanguage)
        val trackRow = database.trackDao().findByExternalUuid(external)!!
        assertEquals("ja", trackRow.primaryLanguage)
        assertTrue(trackRow.isMixedLanguage)

        val linesOnB = database.trackDao().observeLyricLines(song).first()
        assertEquals(listOf("抱きしめて", "別れて", "暗中"), linesOnB.map { it.normalizedText })
        assertEquals(listOf(2_000L, 3_000L, 7_000L), linesOnB.map { it.startTimeMs })
        assertTrue(linesOnB.all { it.versionUuid == "v-b" })
        assertEquals(listOf("Hold me close", "Never let go", "In the dark"), linesOnB.map { it.translationText })
        val contextsOnB = database.trackDao().observeLyricLineContexts(song).first()
        assertTrue(contextsOnB.all { it.current.versionUuid == "v-b" })
        assertTrue(contextsOnB.all { it.previous?.versionUuid in setOf(null, "v-b") })
        assertTrue(contextsOnB.all { it.next?.versionUuid in setOf(null, "v-b") })

        // Search: A-only words vanish, B originals hit their exact B line.
        val search = SearchRepositoryImpl(database.searchDao())
        // The global Lexeme "Never" stays searchable, but no A lyric line may hit.
        assertTrue(
            search.search("Never").first().none {
                it.kind == SearchResultKind.LYRIC_LINE && it.trackId == song
            },
        )
        val hitsB = search.search("暗中").first()
        assertTrue(
            "expected B line hit, got $hitsB",
            hitsB.any {
                it.kind == SearchResultKind.LYRIC_LINE &&
                    it.trackId == song &&
                    it.lyricLineId == linesB[2].lyricLineId
            },
        )
        assertTrue(search.search("抱きしめて").first().any { it.lyricLineId == linesB[0].lyricLineId })

        // Lexeme contexts and review contexts follow the active version only.
        val trackLexemesOnB = lexemeDao.observeTrackLexemes(song).first()
        assertEquals(1, trackLexemesOnB.size)
        assertEquals("残る", trackLexemesOnB.single().surface)
        assertEquals("v-b", trackLexemesOnB.single().versionUuid)
        val review = ReviewRepositoryImpl(lexemeDao)
        val reviewContextsB = review.observeLexemeContexts(fixture.lexemeBId, "ja").first()
        assertEquals(1, reviewContextsB.size)
        assertEquals(linesB[1].lyricLineId, reviewContextsB.single().lyricLineId)
        assertEquals("v-b", reviewContextsB.single().versionUuid)
        assertEquals("別れて", reviewContextsB.single().lineText)
        assertTrue(review.observeLexemeContexts(fixture.lexemeAId, "en").first().isEmpty())
        // The per-line projection keeps its owning version tag; the detail
        // rejects it for the displayed B version.
        assertTrue(
            lexemeDao.observeLineLexemes(linesA[1].lyricLineId).first()
                .all { it.versionUuid == "v-a" },
        )

        // Grammar pack, hints and hidden markers are scoped to the active version.
        assertEquals(fixture.packBId, database.grammarPackDao().observePack(external).first()?.id)
        assertEquals("fixture-B", database.grammarPackDao().observePack(external).first()?.source)
        val hintsB = database.grammarPackDao().observeHintsForTrack(song).first()
        assertEquals(1, hintsB.size)
        assertEquals("pt-b", hintsB.single().pointKey)
        assertEquals(linesB[1].lineKey, hintsB.single().lineKey)
        assertEquals(listOf("pt-b"), database.userContentDao().observeHiddenGrammarPointKeys(external).first())
        assertEquals(fixture.packAId, database.grammarPackDao().observePackForVersion(external, "v-a").first()?.id)

        // Saved clip still exists but supplies no word timing to B's same key.
        val clipsOnB = database.practiceClipDao().observeTrackClips(song).first()
        assertEquals(fixture.clipsBefore, clipsOnB)
        assertEquals(fixture.clipId, clipsOnB.single().id)
        assertEquals("v-a", clipsOnB.single().sourceVersionUuid)
        assertTrue(
            annotationClipWordTimingSource(clipsOnB, PracticeWordTimingSource.Empty, "v-b")
                .timingsFor(linesB[1]).isEmpty(),
        )
        assertEquals(
            1,
            annotationClipWordTimingSource(clipsOnB, PracticeWordTimingSource.Empty, "v-a")
                .timingsFor(linesA[1]).size,
        )

        // No rating, event, occurrence, version or source rows were created.
        assertEquals(fixture.occurrencesBefore, lexemeDao.occurrences().sortedBy { it.occurrenceId })
        assertEquals(fixture.reviewStatesBefore, database.reviewStateDao().states())
        assertEquals(fixture.reviewEventsBefore, database.reviewEventDao().events())
        assertTrue(fixture.reviewStatesBefore.isEmpty())
        assertTrue(fixture.reviewEventsBefore.isEmpty())
        assertEquals(fixture.versionsBefore, database.lyricVersionDao().versionsForTrack(song))
        assertEquals(fixture.sourcesBefore, listOf("v-a", "v-b").map { database.lyricVersionSourceDao().sourceFor(it) })
        val versionByLineId = (linesA + linesB).associate { it.lyricLineId to it.versionUuid }
        val occurrencesAfter = lexemeDao.occurrences()
        assertEquals(2, occurrencesAfter.size)
        assertTrue(occurrencesAfter.all { versionByLineId[it.lyricLineId] != null })
        assertEquals(1, occurrencesAfter.count { versionByLineId[it.lyricLineId] == "v-a" })
        assertEquals(1, occurrencesAfter.count { versionByLineId[it.lyricLineId] == "v-b" })
        // A late write for inactive A is rejected, so no cross-version Occurrence appears.
        val late = lexeme("en", "Never")
        assertEquals(
            LexemeWriteOutcome.Rejected(LexemeWriteRejectionReason.VERSION_NOT_ACTIVE),
            lexemeDao.upsertLexemesForVersion(
                song, "v-a", listOf(write(late, linesA[0].lyricLineId)),
            ),
        )
        assertEquals(2, lexemeDao.occurrences().size)
    }

    private suspend fun assertRestoredA(
        database: LyricAutopsyDatabase,
        fixture: ConsistencyFixture,
    ) {
        val song = fixture.song
        val external = fixture.external
        val linesA = fixture.linesA
        val linesB = fixture.linesB
        assertEquals(
            LyricVersionSwitchOutcome.Switched("v-a", "原版.lrc"),
            fixture.source.switchVersion(song, "v-b", "v-a"),
        )
        val libraryA = database.trackDao().observeLibrary().first().single { it.trackId == song }
        assertEquals("v-a", libraryA.activeVersionUuid)
        assertEquals("en", libraryA.primaryLanguage)
        assertFalse(libraryA.isMixedLanguage)
        val linesOnA = database.trackDao().observeLyricLines(song).first()
        assertEquals(listOf("Hold me close", "Never let go", "In the dark"), linesOnA.map { it.normalizedText })
        assertTrue(linesOnA.all { it.versionUuid == "v-a" })
        val search = SearchRepositoryImpl(database.searchDao())
        assertTrue(
            search.search("暗中").first().none {
                it.kind == SearchResultKind.LYRIC_LINE && it.trackId == song
            },
        )
        assertTrue(
            search.search("Never").first().any {
                it.kind == SearchResultKind.LYRIC_LINE && it.lyricLineId == linesA[1].lyricLineId
            },
        )
        val lexemeDao = database.lexemeDao()
        val review = ReviewRepositoryImpl(lexemeDao)
        val contextsA = review.observeLexemeContexts(fixture.lexemeAId, "en").first()
        assertEquals(1, contextsA.size)
        assertEquals(linesA[1].lyricLineId, contextsA.single().lyricLineId)
        assertEquals("v-a", contextsA.single().versionUuid)
        assertTrue(review.observeLexemeContexts(fixture.lexemeBId, "ja").first().isEmpty())
        assertEquals(fixture.packAId, database.grammarPackDao().observePack(external).first()?.id)
        assertEquals("fixture-A", database.grammarPackDao().observePack(external).first()?.source)
        assertEquals(listOf("pt-a"), database.userContentDao().observeHiddenGrammarPointKeys(external).first())
        assertEquals("pt-a", database.grammarPackDao().observeHintsForTrack(song).first().single().pointKey)
        assertEquals(
            1,
            annotationClipWordTimingSource(fixture.clipsBefore, PracticeWordTimingSource.Empty, "v-a")
                .timingsFor(linesA[1]).size,
        )
        assertEquals(2, lexemeDao.occurrences().size)
        assertTrue(database.reviewStateDao().states().isEmpty())
        assertTrue(database.reviewEventDao().events().isEmpty())
    }

    private suspend fun assertReopenedA(
        database: LyricAutopsyDatabase,
        fixture: ConsistencyFixture,
    ) {
        val song = fixture.song
        val external = fixture.external
        assertEquals("v-a", database.trackLyricStateDao().stateFor(song)?.activeVersionUuid)
        assertFalse(database.trackLyricStateDao().stateFor(song)!!.showTranslations)
        val reopenedTrack = database.trackDao().findByExternalUuid(external)!!
        assertEquals("en", reopenedTrack.primaryLanguage)
        assertFalse(reopenedTrack.isMixedLanguage)
        assertEquals(fixture.versionsBefore, database.lyricVersionDao().versionsForTrack(song))
        assertEquals(fixture.sourcesBefore, listOf("v-a", "v-b").map { database.lyricVersionSourceDao().sourceFor(it) })
        assertEquals(fixture.linesA, database.lexemeDao().lyricLinesForVersion(song, "v-a"))
        assertEquals(fixture.linesB, database.lexemeDao().lyricLinesForVersion(song, "v-b"))
        assertEquals(fixture.occurrencesBefore, database.lexemeDao().occurrences().sortedBy { it.occurrenceId })
        assertEquals(fixture.clipsBefore, database.practiceClipDao().observeTrackClips(song).first())
        assertEquals(fixture.packAId, database.grammarPackDao().observePackForVersion(external, "v-a").first()?.id)
        assertEquals(fixture.packBId, database.grammarPackDao().observePackForVersion(external, "v-b").first()?.id)
        assertEquals(
            setOf("pt-a" to "v-a", "pt-b" to "v-b"),
            database.userContentDao().hiddenGrammarPoints()
                .map { it.pointKey to it.versionUuid }.toSet(),
        )
        assertTrue(database.reviewStateDao().states().isEmpty())
        assertTrue(database.reviewEventDao().events().isEmpty())
    }

    private suspend fun assertReopenedB(
        database: LyricAutopsyDatabase,
        fixture: ConsistencyFixture,
    ) {
        val song = fixture.song
        val external = fixture.external
        assertEquals("v-b", database.trackLyricStateDao().stateFor(song)?.activeVersionUuid)
        val reopenedLinesB = database.trackDao().observeLyricLines(song).first()
        assertEquals(listOf("抱きしめて", "別れて", "暗中"), reopenedLinesB.map { it.normalizedText })
        val reopenedLibrary = database.trackDao().observeLibrary().first().single { it.trackId == song }
        assertEquals("v-b", reopenedLibrary.activeVersionUuid)
        assertEquals("ja", reopenedLibrary.primaryLanguage)
        assertTrue(reopenedLibrary.isMixedLanguage)
        assertEquals(fixture.packBId, database.grammarPackDao().observePack(external).first()?.id)
        assertEquals(listOf("pt-b"), database.userContentDao().observeHiddenGrammarPointKeys(external).first())
        val reopenedSearch = SearchRepositoryImpl(database.searchDao())
        assertTrue(
            reopenedSearch.search("Never").first().none {
                it.kind == SearchResultKind.LYRIC_LINE && it.trackId == song
            },
        )
        assertTrue(
            reopenedSearch.search("暗中").first().any {
                it.kind == SearchResultKind.LYRIC_LINE && it.lyricLineId == fixture.linesB[2].lyricLineId
            },
        )
        assertNull(database.reviewStateDao().stateFor(fixture.lexemeBId))
        assertEquals(2, database.lexemeDao().occurrences().size)
    }

    @Test
    fun switchKeepsOneConsistentVersionAcrossReadsAndSurvivesReopenWithoutNewLearningRecords() =
        runBlocking {
            val dbName = newFileDatabaseName()
            var database = openDatabase(dbName)
            val base = seedConsistencySong(database)
            val seeded = seedConsistencyRecords(database, base)
            val fixture = switchConsistencyToB(database, seeded)
            assertConsistentB(database, fixture)
            assertRestoredA(database, fixture)

            // Close/reopen: both versions, sources, occurrence isolation, packs,
            // hidden markers, clips, language projection and visibility are intact.
            database.close()
            database = openDatabase(dbName)
            assertReopenedA(database, fixture)
            val reopenedSource = RoomLyricVersionManagementSource(
                database.lyricVersionDao(),
                database.trackLyricStateDao(),
            )
            assertEquals(
                LyricVersionSwitchOutcome.Switched("v-b", "校订版.lrc"),
                reopenedSource.switchVersion(fixture.song, "v-a", "v-b"),
            )
            assertReopenedB(database, fixture)
        }
}
