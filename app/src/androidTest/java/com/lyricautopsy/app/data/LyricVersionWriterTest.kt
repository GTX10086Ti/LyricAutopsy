package com.lyricautopsy.app.data

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.library.TrackImportRepositoryImpl
import com.lyricautopsy.app.library.TrackImportResult
import com.lyricautopsy.app.lyricimport.LrcParseResult
import com.lyricautopsy.app.lyricimport.ParsedLyricLine
import com.lyricautopsy.app.trackbundle.AudioMetadata
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackLyrics
import com.lyricautopsy.app.trackbundle.TrackMediaLocator
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Ticket 04: every Song/line/grammar writer maintains the v14 ownership invariants. */
@RunWith(AndroidJUnit4::class)
class LyricVersionWriterTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val opened = mutableListOf<LyricAutopsyDatabase>()
    private val files = mutableListOf<String>()

    @After
    fun tearDown() {
        opened.forEach { runCatching { it.close() } }
        files.forEach { name ->
            val path = context.getDatabasePath(name)
            path.delete()
            File(path.path + "-wal").delete()
            File(path.path + "-shm").delete()
        }
    }

    @Test
    fun repositoryImportCreatesOneFreshVersionStateAndSyncsProjectionAcrossReopen() = runBlocking {
        val dbName = "writer-import-${UUID.randomUUID()}.db"
        files += dbName
        var database = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        opened += database
        val repository = TrackImportRepositoryImpl(database.trackDao(), FakeImportEnvironment)
        val bundle = TrackBundle(
            draftId = "draft",
            metadata = AudioMetadata("Imported", "Artist", 60_000L),
            mediaLocator = TrackMediaLocator("content://audio/imported", AudioUriPermissionState.Persisted),
            lyrics = TrackLyrics(
                fileName = "zh-hans.lrc",
                parseResult = LrcParseResult(
                    listOf(
                        ParsedLyricLine(1_000L, "你好", "[00:01.00]你好", 1),
                        ParsedLyricLine(3_000L, "世界", "[00:03.00]世界", 2),
                    ),
                ),
            ),
            sourceFingerprint = "writer-fingerprint-import",
        )
        val result = repository.persist(
            bundle = bundle,
            primaryLanguage = "ja",
            isMixedLanguage = true,
            lineLanguages = listOf("ja", "en"),
        )
        assertTrue(result is TrackImportResult.Saved)
        val saved = result as TrackImportResult.Saved
        assertNotNull(UUID.fromString(saved.externalUuid))

        suspend fun assertPersisted(db: LyricAutopsyDatabase) {
            val track = db.trackDao().findByExternalUuid(saved.externalUuid)!!
            assertEquals(saved.trackId, track.trackId)
            assertEquals("ja", track.primaryLanguage)
            assertTrue(track.isMixedLanguage)
            val versions = db.lyricVersionDao().versionsForTrack(saved.trackId)
            assertEquals(1, versions.size)
            val version = versions.single()
            assertNotNull(UUID.fromString(version.versionUuid))
            assertNotEquals(saved.externalUuid, version.versionUuid)
            assertEquals("zh-hans.lrc", version.displayName)
            assertEquals("zh-hans.lrc", version.fileName)
            assertEquals("ja", version.primaryLanguage)
            assertTrue(version.isMixedLanguage)
            assertEquals("NONE", version.splitRule)
            assertNull(version.separator)
            assertNull(version.contentFingerprint)
            assertEquals(track.createdAt, version.createdAt)
            assertNull(db.lyricVersionSourceDao().sourceFor(version.versionUuid))
            val state = db.trackLyricStateDao().stateFor(saved.trackId)!!
            assertEquals(version.versionUuid, state.activeVersionUuid)
            assertTrue(state.showTranslations)
            val lines = db.trackDao().observeLyricLines(saved.trackId).first()
            assertEquals(listOf("你好", "世界"), lines.map { it.normalizedText })
            assertEquals(listOf(version.versionUuid, version.versionUuid), lines.map { it.versionUuid })
            assertEquals(listOf("ja", "en"), lines.map { it.language })
            assertTrue(lines.all { it.translationText == null && it.translationRow == null })
            assertTrue(lines.all { it.inlineRangesJson == null })
            val media = db.trackDao().mediaSourcesForTrack(saved.trackId).single()
            assertNull(media.byteSize)
            assertNull(media.audioSha256)
            assertEquals(0, media.recordingRevision)
            assertEquals(1, db.lyricVersionDao().countForTrack(saved.trackId))
            assertEquals(0, count(db, "lyric_version_sources"))
        }

        assertPersisted(database)

        // Close and reopen the same file: no partial rows and the same version survives.
        database.close()
        database = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        opened += database
        assertPersisted(database)
    }

    @Test
    fun legacyFixtureWriterCreatesDeterministicLegacyVersionStateAndLineKeys() = runBlocking {
        val db = newInMemory()
        val track = track("legacy-song", primaryLanguage = "en", mixed = false, createdAt = 123L)
        val trackId = db.trackDao().insertTrack(track)
        val versions = db.lyricVersionDao().versionsForTrack(trackId)
        assertEquals(1, versions.size)
        with(versions.single()) {
            assertEquals("legacy-song", versionUuid)
            assertEquals(trackId, this.trackId)
            assertEquals("原有歌词", displayName)
            assertNull(fileName)
            assertEquals("en", primaryLanguage)
            assertFalse(isMixedLanguage)
            assertEquals("LEGACY", splitRule)
            assertNull(separator)
            assertNull(contentFingerprint)
            assertEquals(123L, createdAt)
        }
        val state = db.trackLyricStateDao().stateFor(trackId)!!
        assertEquals("legacy-song", state.activeVersionUuid)
        assertTrue(state.showTranslations)
        assertNull(db.lyricVersionSourceDao().sourceFor("legacy-song"))

        db.trackDao().insertLyricLines(
            listOf(
                line(trackId, order = 1, text = "Go"),
                line(trackId, order = 2, text = "Go"),
            ),
        )
        val stored = db.trackDao().observeLyricLines(trackId).first()
        assertEquals(setOf("en|Go|1", "en|Go|2"), stored.map { it.lineKey }.toSet())
        assertEquals(setOf("legacy-song"), stored.map { it.versionUuid }.toSet())

        val mediaTrackId = db.trackDao().insertTrackWithMediaSource(
            track("legacy-media", primaryLanguage = "ja", mixed = true, createdAt = 456L),
            MediaSourceEntity(
                trackId = 0L,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://media/legacy",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "PERSISTED",
                permissionDetail = null,
                createdAt = 456L,
            ),
        )
        val mediaVersion = db.lyricVersionDao().versionsForTrack(mediaTrackId).single()
        assertEquals("legacy-media", mediaVersion.versionUuid)
        assertEquals("LEGACY", mediaVersion.splitRule)
        assertEquals("ja", mediaVersion.primaryLanguage)
        assertTrue(mediaVersion.isMixedLanguage)
        assertEquals("legacy-media", db.trackLyricStateDao().stateFor(mediaTrackId)!!.activeVersionUuid)
    }

    @Test
    fun activationIsGuardedSynchronizesProjectionAndProtectsActiveDeletion() = runBlocking {
        val db = newInMemory()
        val trackAId = db.trackDao().insertTrack(track("songA", primaryLanguage = "en", mixed = false))
        val trackBId = db.trackDao().insertTrack(track("songB", primaryLanguage = "ja", mixed = false))
        db.trackDao().insertLyricLines(
            listOf(line(trackAId, order = 1, text = "Go").copy(lineKey = "en|Go|1")),
        )

        val v2 = db.lyricVersionDao().createVersion(
            trackId = trackAId,
            displayName = "新版歌词",
            fileName = "v2.lrc",
            primaryLanguage = "ja",
            isMixedLanguage = true,
            createdAt = 200L,
        )
        assertNotEquals("songA", v2.versionUuid)
        assertNotEquals("songB", v2.versionUuid)
        assertEquals(2, db.lyricVersionDao().countForTrack(trackAId))
        assertEquals(1, db.trackLyricStateDao().setShowTranslations(trackAId, false))

        // Stale expected selection leaves state and language projection untouched.
        assertEquals(0, db.trackLyricStateDao().activateGuarded(trackAId, "stale", v2.versionUuid))
        assertEquals(0, db.trackLyricStateDao().activate(trackAId, "stale", v2.versionUuid))
        assertEquals("songA", db.trackLyricStateDao().stateFor(trackAId)!!.activeVersionUuid)
        assertEquals("en", db.trackDao().findByExternalUuid("songA")!!.primaryLanguage)
        assertFalse(db.trackDao().findByExternalUuid("songA")!!.isMixedLanguage)

        // Cross-Song activation is rejected by the guard and by the composite FK.
        assertEquals(0, db.trackLyricStateDao().activateGuarded(trackAId, "songA", "songB"))
        assertEquals(0, db.trackLyricStateDao().activate(trackAId, "songA", "songB"))
        failWith<SQLiteConstraintException> {
            db.openHelper.writableDatabase.execSQL(
                "UPDATE track_lyric_state SET activeVersionUuid = 'songB' WHERE trackId = $trackAId",
            )
        }
        assertEquals("songA", db.trackLyricStateDao().stateFor(trackAId)!!.activeVersionUuid)
        assertEquals("en", db.trackDao().findByExternalUuid("songA")!!.primaryLanguage)
        assertFalse(db.trackDao().findByExternalUuid("songA")!!.isMixedLanguage)

        // Successful activation copies both projection fields; visibility is preserved.
        assertEquals(1, db.trackLyricStateDao().activate(trackAId, "songA", v2.versionUuid))
        val state = db.trackLyricStateDao().stateFor(trackAId)!!
        assertEquals(v2.versionUuid, state.activeVersionUuid)
        assertFalse(state.showTranslations)
        val projected = db.trackDao().findByExternalUuid("songA")!!
        assertEquals("ja", projected.primaryLanguage)
        assertTrue(projected.isMixedLanguage)
        // Active-only read now sees only the new version (empty until its line arrives).
        assertTrue(db.trackDao().observeLyricLines(trackAId).first().isEmpty())

        // Equal keys in different versions are allowed; duplicates inside one version are rejected.
        db.trackDao().insertLyricLinesForVersion(
            trackAId,
            v2.versionUuid,
            listOf(line(trackAId, order = 1, text = "Go").copy(lineKey = "en|Go|1")),
        )
        assertEquals(
            listOf(v2.versionUuid),
            db.trackDao().observeLyricLines(trackAId).first().map { it.versionUuid },
        )
        failWith<SQLiteConstraintException> {
            db.trackDao().insertLyricLinesForVersion(
                trackAId,
                v2.versionUuid,
                listOf(line(trackAId, order = 2, text = "Go").copy(lineKey = "en|Go|1")),
            )
        }
        failWith<IllegalArgumentException> {
            db.trackDao().insertLyricLinesForVersion(
                trackAId,
                "songB",
                listOf(line(trackAId, order = 3, text = "Cross")),
            )
        }

        // The active version cannot be deleted by the guard or by raw SQL (NO ACTION FK).
        assertEquals(0, db.lyricVersionDao().deleteInactive(trackAId, v2.versionUuid))
        failWith<SQLiteConstraintException> {
            db.openHelper.writableDatabase.execSQL(
                "DELETE FROM lyric_versions WHERE trackId = $trackAId AND versionUuid = '${v2.versionUuid}'",
            )
        }
        assertEquals(v2.versionUuid, db.trackLyricStateDao().stateFor(trackAId)!!.activeVersionUuid)

        // Deleting the now-inactive legacy version cascades its own lines and keeps the state.
        assertEquals(1, db.lyricVersionDao().deleteInactive(trackAId, "songA"))
        assertNull(db.lyricVersionDao().versionFor(trackAId, "songA"))
        assertEquals(
            0,
            countWhere(
                db,
                "SELECT COUNT(*) FROM lyric_lines WHERE trackId = $trackAId AND versionUuid = 'songA'",
            ),
        )
        assertEquals(1, db.lyricVersionDao().countForTrack(trackAId))
        assertEquals(v2.versionUuid, db.trackLyricStateDao().stateFor(trackAId)!!.activeVersionUuid)
        assertEquals(0, db.lyricVersionDao().deleteInactive(trackAId, v2.versionUuid))
    }

    @Test
    fun missingOrDuplicateStateAndCrossSongTargetsAreIntegrityErrors() = runBlocking {
        val db = newInMemory()
        val trackAId = db.trackDao().insertTrack(track("songA"))
        db.trackDao().insertTrack(track("songB"))
        val ownedV2 = db.lyricVersionDao().createVersion(trackAId, "owned-v2")
        val foreignVersion = db.lyricVersionDao().createVersion(
            db.trackDao().findByExternalUuid("songB")!!.trackId,
            "foreign",
        )

        // One state per Song: the primary key rejects a duplicate row.
        failWith<SQLiteConstraintException> {
            db.trackDao().insertTrackLyricState(
                TrackLyricStateEntity(trackAId, ownedV2.versionUuid, showTranslations = true),
            )
        }
        // Blank / foreign targets never pass a writer seam.
        failWith<IllegalArgumentException> {
            db.trackDao().insertLyricLinesForVersion(
                trackAId,
                foreignVersion.versionUuid,
                listOf(line(trackAId, 1, "Foreign")),
            )
        }
        failWith<IllegalArgumentException> {
            db.trackDao().insertLyricLinesForVersion(
                trackAId,
                "",
                listOf(line(trackAId, 1, "Blank")),
            )
        }

        // A missing state row is an integrity error, never a newest-version fallback.
        db.openHelper.writableDatabase.execSQL("DELETE FROM track_lyric_state WHERE trackId = $trackAId")
        assertNull(db.trackLyricStateDao().stateFor(trackAId))
        failWith<IllegalStateException> {
            db.trackLyricStateDao().requireActiveVersionUuid(trackAId)
        }
        failWith<IllegalStateException> {
            db.trackDao().insertLyricLines(listOf(line(trackAId, 1, "No state")))
        }
        failWith<IllegalStateException> {
            db.grammarPackDao().upsertPackMetadata("songA", grammarMetadata(), 100L)
        }
        failWith<IllegalArgumentException> {
            db.grammarPackDao().applyImportForVersion(
                trackExternalUuid = "songA",
                versionUuid = foreignVersion.versionUuid,
                metadata = grammarMetadata(),
                importedAt = 100L,
                lines = emptyList(),
            )
        }
        Unit
    }

    @Test
    fun grammarAndHiddenMarkerWritersScopeByOwnedVersionAndHonorUniqueness() = runBlocking {
        val db = newInMemory()
        val trackAId = db.trackDao().insertTrack(track("songA", primaryLanguage = "en"))
        val lexemeDao = db.lexemeDao()
        val userContentRepository = UserContentRepositoryImpl(db.userContentDao(), lexemeDao)
        val v2 = db.lyricVersionDao().createVersion(
            trackId = trackAId,
            displayName = "v2",
            primaryLanguage = "ja",
            isMixedLanguage = true,
        )

        val firstPack = db.grammarPackDao().upsertPackMetadata("songA", grammarMetadata(), 100L)
        assertEquals(
            "songA",
            columnString(db, "SELECT versionUuid FROM grammar_packs WHERE id = $firstPack"),
        )
        failWith<SQLiteConstraintException> {
            db.grammarPackDao().insertPack(
                GrammarPackEntity(
                    trackExternalUuid = "songA",
                    schemaVersion = 1,
                    source = "external-llm-request",
                    model = null,
                    promptVersion = null,
                    explanationLanguage = null,
                    lyricsFingerprint = "lf",
                    trackFingerprint = "fp",
                    primaryLanguage = "en",
                    batchIndex = null,
                    batchTotal = null,
                    packGeneratedAt = null,
                    importedAt = 101L,
                    versionUuid = "songA",
                ),
            )
        }

        // Switch to the second version: a legacy call site resolves the active version.
        assertEquals(1, db.trackLyricStateDao().activate(trackAId, "songA", v2.versionUuid))
        val secondPack = db.grammarPackDao().applyImport(
            trackExternalUuid = "songA",
            metadata = grammarMetadata().copy(model = "model-v2"),
            importedAt = 200L,
            lines = listOf(
                GrammarLinePersistence(
                    lineKey = "en|Go|1",
                    lineOrder = 1,
                    text = "Go",
                    textHash = "hash",
                    language = "en",
                    points = listOf(GrammarPointPersistence("type", "Go", "hint", 1)),
                ),
            ),
        )
        assertNotEquals(firstPack, secondPack)
        assertEquals(
            v2.versionUuid,
            columnString(db, "SELECT versionUuid FROM grammar_packs WHERE id = $secondPack"),
        )
        assertEquals(2, countWhere(db, "SELECT COUNT(*) FROM grammar_packs WHERE trackExternalUuid = 'songA'"))
        assertEquals(
            v2.versionUuid,
            columnString(
                db,
                "SELECT gp.versionUuid FROM grammar_pack_lines gl JOIN grammar_packs gp ON gp.id = gl.packId " +
                    "WHERE gl.packId = $secondPack",
            ),
        )
        failWith<SQLiteConstraintException> {
            db.grammarPackDao().insertPack(
                GrammarPackEntity(
                    trackExternalUuid = "songA",
                    schemaVersion = 1,
                    source = "external-llm-request",
                    model = null,
                    promptVersion = null,
                    explanationLanguage = null,
                    lyricsFingerprint = "lf",
                    trackFingerprint = "fp",
                    primaryLanguage = "en",
                    batchIndex = null,
                    batchTotal = null,
                    packGeneratedAt = null,
                    importedAt = 201L,
                    versionUuid = v2.versionUuid,
                ),
            )
        }

        // Hidden markers follow the active version and reject duplicates inside one version.
        userContentRepository.setGrammarPointHidden("songA", "en|Go|1", "p1", true)
        assertEquals(
            listOf("p1"),
            db.userContentDao().observeHiddenGrammarPointKeys("songA").first(),
        )
        assertEquals(
            1,
            countWhere(
                db,
                "SELECT COUNT(*) FROM hidden_grammar_points WHERE trackExternalUuid = 'songA' " +
                    "AND versionUuid = '${v2.versionUuid}' AND pointKey = 'p1'",
            ),
        )
        // DAO insert is IGNORE-idempotent; raw duplicate still hits the unique index.
        db.userContentDao().insertHiddenGrammarPoint(
            HiddenGrammarPointEntity(
                trackExternalUuid = "songA",
                lineKey = "en|Go|1",
                pointKey = "p1",
                createdAt = 300L,
                versionUuid = v2.versionUuid,
            ),
        )
        assertEquals(
            1,
            countWhere(
                db,
                "SELECT COUNT(*) FROM hidden_grammar_points WHERE trackExternalUuid = 'songA' " +
                    "AND versionUuid = '${v2.versionUuid}' AND pointKey = 'p1'",
            ),
        )
        failWith<SQLiteConstraintException> {
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO hidden_grammar_points (trackExternalUuid, lineKey, pointKey, createdAt, versionUuid) " +
                    "VALUES ('songA', 'en|Go|1', 'p1', 301, '${v2.versionUuid}')",
            )
        }

        // Back on the legacy version, the same point key may be hidden independently.
        assertEquals(1, db.trackLyricStateDao().activate(trackAId, v2.versionUuid, "songA"))
        userContentRepository.setGrammarPointHidden("songA", "en|Go|1", "p1", true)
        userContentRepository.setGrammarPointHidden("songA", "en|Go|1", "p2", true)
        assertEquals(
            setOf("p1", "p2"),
            db.userContentDao().observeHiddenGrammarPointKeys("songA").first().toSet(),
        )
        assertEquals(
            1,
            countWhere(
                db,
                "SELECT COUNT(*) FROM hidden_grammar_points WHERE trackExternalUuid = 'songA' " +
                    "AND versionUuid = 'songA' AND pointKey = 'p1'",
            ),
        )
    }

    private fun newInMemory(): LyricAutopsyDatabase =
        Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also { opened += it }

    private fun track(
        uuid: String,
        primaryLanguage: String? = "en",
        mixed: Boolean = false,
        createdAt: Long = 10L,
    ) = TrackEntity(
        externalUuid = uuid,
        title = "Title $uuid",
        artist = "Artist",
        durationMs = 60_000L,
        primaryLanguage = primaryLanguage,
        isMixedLanguage = mixed,
        sourceFingerprint = "fingerprint-$uuid",
        createdAt = createdAt,
    )

    private fun line(
        trackId: Long,
        order: Int,
        text: String,
        versionUuid: String = "",
    ) = LyricLineEntity(
        trackId = trackId,
        versionUuid = versionUuid,
        lineOrder = order,
        rawStartTimeMs = order * 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[00:0$order.00]$text",
        startTimeMs = order * 1_000L,
        endTimeMs = (order + 1) * 1_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
    )

    private fun grammarMetadata() = GrammarPackMetadata(
        schemaVersion = 1,
        source = "external-llm-request",
        model = null,
        promptVersion = null,
        explanationLanguage = null,
        lyricsFingerprint = "lf",
        trackFingerprint = "fp",
        primaryLanguage = "en",
        batchIndex = null,
        batchTotal = null,
        packGeneratedAt = null,
    )

    private fun count(db: LyricAutopsyDatabase, table: String): Int =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM `$table`", emptyArray()).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }

    private fun countWhere(db: LyricAutopsyDatabase, sql: String): Int =
        db.openHelper.readableDatabase.query(sql, emptyArray()).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }

    private fun columnString(db: LyricAutopsyDatabase, sql: String): String? =
        db.openHelper.readableDatabase.query(sql, emptyArray()).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }

    private object FakeImportEnvironment : AudioImportEnvironment {
        override fun resolveDisplayName(uriString: String): String = "imported.mp3"
        override fun persistReadPermission(uriString: String) = Unit
        override fun hasPersistedReadPermission(uriString: String): Boolean = true
    }
}

private suspend inline fun <reified T : Throwable> failWith(block: suspend () -> Unit): T {
    try {
        block()
    } catch (error: Throwable) {
        if (error is T) return error
        throw AssertionError("Expected ${T::class.java.simpleName}, got ${error::class.java.name}: ${error.message}", error)
    }
    throw AssertionError("Expected ${T::class.java.simpleName} to be thrown")
}
