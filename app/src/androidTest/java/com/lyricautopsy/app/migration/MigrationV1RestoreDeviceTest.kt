package com.lyricautopsy.app.migration

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LegacySchemaFixtures
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricAutopsyMigrations
import com.lyricautopsy.app.data.LyricVersionEntity
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.data.grammarPointKey
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonValue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Ticket 15: restore a v1 backup into the upgraded v15 library and verify the
 * same identities, failure rollback and staged-audio cleanup on device.
 */
@RunWith(AndroidJUnit4::class)
class MigrationV1RestoreDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val cleanups = mutableListOf<() -> Unit>()

    @After
    fun cleanUp() {
        cleanups.asReversed().forEach { runCatching(it) }
        cleanups.clear()
    }

    @Test
    fun corruptedRequiredLinkRollsBackAndDiscardsOnlyThisAttemptsStagedAudio() = runBlocking {
        val dbName = "v1-restore-corrupt-${System.nanoTime()}.db"
        val database = openDatabase(dbName)
        val audioDir = File(context.cacheDir, "v1-restore-audio-${System.nanoTime()}").apply {
            assertTrue(mkdirs())
        }
        cleanups += {
            audioDir.deleteRecursively()
            deleteDatabase(dbName)
        }
        val keepFile = File(audioDir, "unrelated-attempt.keep").apply {
            writeText("keep")
        }
        val store = FileMigrationImportAudioStore(audioDir)
        val fileService = DefaultMigrationImportService(database.migrationImportDao(), store)

        val seededTrackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "existing-song",
                title = "Existing",
                artist = null,
                durationMs = 1_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "existing-fp",
                createdAt = 1L,
            ),
        )
        assertTrue(seededTrackId > 0L)
        val before = rowCounts(database)

        val bytes = validPackedPackage()
        val read = fileService.preview { ByteArrayInputStream(bytes) }
        val ready = read as? MigrationImportRead.Ready
            ?: throw AssertionError("valid fixture was rejected: ${(read as MigrationImportRead.Rejected).reason}")
        assertTrue(ready.preview.audio.any { it.state == MigrationAudioImportState.PACKED })

        // Corrupt a mandatory parent link after preview: the write must fail
        // and roll back everything, then discard only the audio staged here.
        val corrupted = ready.copy(
            snapshot = ready.snapshot.copy(
                occurrences = listOf(
                    ExportedOccurrence(
                        lexemeUuid = LEXEME,
                        trackUuid = TRACK_A,
                        lineKey = "en|missing-line|1",
                        language = "en",
                        surface = "linger",
                        utf16Start = 0,
                        utf16End = 6,
                        contextualMeaning = null,
                        provenance = null,
                        createdAt = 1L,
                    ),
                ),
            ),
        )
        var failure: Throwable? = null
        try {
            fileService.confirm(
                MigrationImportPrepared(corrupted, { ByteArrayInputStream(bytes) }),
                MigrationImportMode.MERGE,
            )
        } catch (caught: Throwable) {
            failure = caught
        }
        assertTrue("expected unresolved-link failure, got $failure", failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().contains("en|missing-line|1"))

        assertEquals(before, rowCounts(database))
        assertNull(database.migrationImportDao().trackIdFor(TRACK_A))
        val stagedAfterFailure = audioDir.walkTopDown().filter { it.isFile }.map { it.relativeTo(audioDir).path }.toList()
        assertEquals(listOf(keepFile.name), stagedAfterFailure)
        assertFalse(File(audioDir, "audio_track-a.mp3").exists())

        database.close()
        val reopened = openDatabase(dbName)
        cleanups += { runCatching { reopened.close() } }
        assertEquals(before, rowCounts(reopened))
        assertNull(reopened.migrationImportDao().trackIdFor(TRACK_A))
        assertTrue(keepFile.exists())
        assertEquals("keep", keepFile.readText())
    }

    @Test
    fun restoresLegacyV1FixtureWithFreshLocalIdsMatchesUpgradedLibraryAfterReopen() = runBlocking {
        val suffix = System.nanoTime()
        val referenceName = "legacy-v13-upgraded-$suffix.db"
        val targetName = "legacy-v1-restored-$suffix.db"
        cleanups += {
            deleteDatabase(referenceName)
            deleteDatabase(targetName)
        }
        seedPopulatedV13(referenceName)
        val upgraded = openMigratedV15(referenceName)
        cleanups += { runCatching { upgraded.close() } }

        val packageBytes = buildV1Package(upgraded)

        val target = openDatabase(targetName)
        // Populate unrelated local rows so every restored local row id differs
        // from the v13 source ids the package was created from.
        val unrelatedTrackId = target.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "unrelated-song",
                title = "Unrelated",
                artist = null,
                durationMs = 5_000L,
                primaryLanguage = "fr",
                isMixedLanguage = false,
                sourceFingerprint = "unrelated-fp",
                createdAt = 1L,
            ),
        )
        val unrelatedLexemeId = target.migrationImportDao().insertLexeme(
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
        assertTrue(unrelatedTrackId > 0L && unrelatedLexemeId > 0L)

        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val read = service.preview { ByteArrayInputStream(packageBytes) }
        val ready = read as? MigrationImportRead.Ready
            ?: throw AssertionError("legacy fixture rejected: ${(read as MigrationImportRead.Rejected).reason}")
        assertEquals(MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION, ready.preview.schemaVersion)
        assertEquals(MigrationSections.ALL_V1, ready.preview.verifiedSections.map { it.name })
        assertFalse(ready.preview.isBlocked)

        val result = service.confirm(
            MigrationImportPrepared(ready) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.MERGE,
        )
        assertEquals(2, result.insertedTracks)
        assertEquals(2, result.insertedOccurrences)

        target.close()
        upgraded.close()
        val reopenedTarget = openDatabase(targetName)
        val reopenedReference = openDatabase(referenceName)
        cleanups += { runCatching { reopenedTarget.close() } }
        cleanups += { runCatching { reopenedReference.close() } }

        assertEquals("Room schema counter stays v16", listOf(listOf("16")), queryRows(reopenedTarget, "PRAGMA user_version"))
        assertEquals(
            listOf(
                listOf(
                    "legacy-song-a", "legacy-song-a", "原有歌词", null, "en", "0",
                    "LEGACY", null, null, "10", "legacy-song-a", "1",
                ),
                listOf(
                    "legacy-song-b", "legacy-song-b", "原有歌词", null, null, "1",
                    "LEGACY", null, null, "11", "legacy-song-b", "1",
                ),
            ),
            queryRows(
                reopenedTarget,
                "SELECT t.externalUuid, v.versionUuid, v.displayName, v.fileName, v.primaryLanguage, " +
                    "v.isMixedLanguage, v.splitRule, v.separator, v.contentFingerprint, v.createdAt, " +
                    "s.activeVersionUuid, s.showTranslations FROM lyric_versions v " +
                    "JOIN tracks t ON t.id = v.trackId JOIN track_lyric_state s ON s.trackId = t.id " +
                    "WHERE t.externalUuid IN (?, ?) ORDER BY t.externalUuid",
                TRACK_A,
                TRACK_B,
            ),
        )
        assertEquals(
            logicalSnapshot(reopenedReference, TRACK_A, TRACK_B, LEXEME),
            logicalSnapshot(reopenedTarget, TRACK_A, TRACK_B, LEXEME),
        )

        // Fresh local ids: source v13 ids 7/8/11/12/13/14/15/51/61 never survive.
        val referenceIds = localIdSummary(reopenedReference)
        val restoredIds = localIdSummary(reopenedTarget)
        for (label in referenceIds.keys) {
            if (label == "versions") continue
            assertNotEquals("$label local ids must be freshly allocated", referenceIds[label], restoredIds[label])
        }
        assertEquals("legacy-song-a,legacy-song-b", restoredIds["versions"])
        assertEquals("legacy-song-a,legacy-song-b", referenceIds["versions"])
        assertEquals(
            listOf(listOf("1"), listOf("2")),
            queryRows(
                reopenedTarget,
                "SELECT schemaVersion FROM grammar_packs " +
                    "WHERE trackExternalUuid IN (?, ?) ORDER BY trackExternalUuid",
                TRACK_A,
                TRACK_B,
            ),
        )
        assertEquals(
            listOf(listOf("0")),
            queryRows(
                reopenedTarget,
                "SELECT COUNT(*) FROM lyric_version_sources s " +
                    "JOIN lyric_versions v ON v.versionUuid = s.versionUuid " +
                    "JOIN tracks t ON t.id = v.trackId WHERE t.externalUuid IN (?, ?)",
                TRACK_A,
                TRACK_B,
            ),
        )

        val beforeRepeat = logicalSnapshot(reopenedTarget, TRACK_A, TRACK_B, LEXEME)
        val repeatService = DefaultMigrationImportService(
            reopenedTarget.migrationImportDao(), InMemoryMigrationImportAudioStore(),
        )
        val repeatPreview = repeatService.preview { ByteArrayInputStream(packageBytes) }
            as MigrationImportRead.Ready
        val repeat = repeatService.confirm(
            MigrationImportPrepared(repeatPreview) { ByteArrayInputStream(packageBytes) },
            MigrationImportMode.MERGE,
        )
        assertEquals(0, repeat.insertedTracks)
        assertEquals(2, repeat.keptTracks)
        assertEquals(beforeRepeat, logicalSnapshot(reopenedTarget, TRACK_A, TRACK_B, LEXEME))
        assertEquals(
            listOf(listOf("0")),
            queryRows(
                reopenedTarget,
                "SELECT COUNT(*) FROM practice_clips c " +
                    "JOIN tracks t ON t.id = c.trackId WHERE t.externalUuid IN (?, ?)",
                TRACK_A,
                TRACK_B,
            ),
        )
        assertEquals(
            listOf(listOf("0")),
            queryRows(
                reopenedTarget,
                "SELECT COUNT(*) FROM lyric_lines ll JOIN tracks t ON t.id = ll.trackId " +
                    "WHERE t.externalUuid IN (?, ?) AND (ll.translationText IS NOT NULL " +
                    "OR ll.translationRow IS NOT NULL OR ll.inlineRangesJson IS NOT NULL)",
                TRACK_A,
                TRACK_B,
            ),
        )
    }

    @Test
    fun v1RestoreRejectsExistingSongMissingStateInBothModesAfterPreview() = runBlocking {
        val bytes = validPackedPackage()
        for (mode in MigrationImportMode.entries) {
            val dbName = "v1-missing-state-${mode.name.lowercase()}-${System.nanoTime()}.db"
            val database = openDatabase(dbName)
            cleanups += { deleteDatabase(dbName) }
            val service = DefaultMigrationImportService(
                database.migrationImportDao(), InMemoryMigrationImportAudioStore(),
            )
            val ready = service.preview { ByteArrayInputStream(bytes) }
                as? MigrationImportRead.Ready ?: throw AssertionError("v1 package rejected")
            val trackId = database.trackDao().insertTrack(
                TrackEntity(
                    externalUuid = TRACK_A, title = "Raced in", artist = "Artist",
                    durationMs = 120_000L, primaryLanguage = "en", isMixedLanguage = false,
                    sourceFingerprint = "race-$mode", createdAt = 10L,
                ),
            )
            database.openHelper.writableDatabase.execSQL(
                "DELETE FROM track_lyric_state WHERE trackId = ?", arrayOf(trackId),
            )
            val before = rowCounts(database)
            var failure: Throwable? = null
            try {
                service.confirm(
                    MigrationImportPrepared(ready) { ByteArrayInputStream(bytes) }, mode,
                )
            } catch (caught: Throwable) {
                failure = caught
            }
            assertTrue("$mode must reject missing state", failure is IllegalStateException)
            database.close()
            val reopened = openDatabase(dbName)
            assertEquals(before, rowCounts(reopened))
            assertEquals(0, queryRows(
                reopened, "SELECT COUNT(*) FROM track_lyric_state WHERE trackId = ?", trackId.toString(),
            ).single().single()?.toInt())
            assertEquals(1, queryRows(
                reopened, "SELECT COUNT(*) FROM tracks WHERE externalUuid = ?", TRACK_A,
            ).single().single()?.toInt() ?: 0)
        }
    }

    @Test
    fun v1ReplaceZeroRowGuardDiscardsStagedAudioAndReopensUnchanged() = runBlocking {
        val suffix = System.nanoTime()
        val dbName = "v1-zero-guard-$suffix.db"
        val audioDir = File(context.cacheDir, "v1-zero-guard-audio-$suffix").apply { assertTrue(mkdirs()) }
        cleanups += { deleteDatabase(dbName); audioDir.deleteRecursively() }
        val database = openDatabase(dbName)
        val trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = TRACK_A, title = "Local", artist = "Local Artist",
                durationMs = 60_000L, primaryLanguage = "en", isMixedLanguage = false,
                sourceFingerprint = "local-$suffix", createdAt = 1L,
            ),
        )
        database.trackDao().insertLyricVersion(
            LyricVersionEntity(
                versionUuid = "local-active-$suffix", trackId = trackId,
                displayName = "Local active", fileName = null, primaryLanguage = "ja",
                isMixedLanguage = false, splitRule = "NONE", separator = null,
                contentFingerprint = null, createdAt = 2L,
            ),
        )
        assertEquals(
            com.lyricautopsy.app.data.LyricVersionActivationResult.SWITCHED,
            database.trackLyricStateDao().activateFromSelection(trackId, TRACK_A, "local-active-$suffix"),
        )
        val packageBytes = validPackedPackage()
        val service = DefaultMigrationImportService(
            database.migrationImportDao(), FileMigrationImportAudioStore(audioDir),
        )
        val ready = service.preview { ByteArrayInputStream(packageBytes) }
            as? MigrationImportRead.Ready ?: throw AssertionError("v1 package rejected")
        val before = rowCounts(database)
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER ignore_restore_activation BEFORE UPDATE OF activeVersionUuid " +
                "ON track_lyric_state BEGIN SELECT RAISE(IGNORE); END",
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
        assertTrue("expected zero-row guarded activation, got $failure", failure is IllegalStateException)
        assertEquals(before, rowCounts(database))
        assertTrue(audioDir.walkTopDown().none { it.isFile })
        database.close()
        val reopened = openDatabase(dbName)
        assertEquals(before, rowCounts(reopened))
        assertEquals(
            "local-active-$suffix",
            reopened.trackLyricStateDao().activeVersionUuid(trackId),
        )
        assertTrue(audioDir.walkTopDown().none { it.isFile })
    }

    private fun openMigratedV15(name: String): LyricAutopsyDatabase {
        val db = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .addMigrations(
                LyricAutopsyMigrations.MIGRATION_11_12,
                LyricAutopsyMigrations.MIGRATION_12_13,
                LyricAutopsyMigrations.MIGRATION_13_14,
                LyricAutopsyMigrations.MIGRATION_14_15,
                LyricAutopsyMigrations.MIGRATION_15_16,
            )
            .allowMainThreadQueries()
            .build()
        cleanups += { runCatching { db.close() } }
        return db
    }

    private suspend fun buildV1Package(db: LyricAutopsyDatabase): ByteArray {
        val trackSnapshot = RoomMigrationTrackExportSource(db.migrationTrackExportDao()).snapshot()
        val lexemeSnapshot = RoomMigrationLexemeExportSource(db.migrationLexemeExportDao()).snapshot()
        val reviewSnapshot = RoomMigrationReviewExportSource(db.migrationReviewExportDao()).snapshot()
        val grammarSnapshot = RoomMigrationGrammarExportSource(db.migrationGrammarExportDao()).snapshot()
        val userSnapshot = RoomMigrationUserContentExportSource(
            db.migrationUserContentExportDao(),
        ).snapshot()
        val sections = linkedMapOf(
            MigrationSections.TRACKS to encodeLegacyTracks(trackSnapshot.tracks),
            MigrationSections.LYRIC_LINES to encodeLegacyLines(trackSnapshot.lyricLines),
            MigrationSections.LEXEMES to MigrationLexemeExport.encodeLexemes(
                lexemeSnapshot.lexemes,
            ),
            MigrationSections.OCCURRENCES to encodeLegacyOccurrences(
                lexemeSnapshot.occurrences,
            ),
            MigrationSections.REVIEW_STATES to MigrationReviewExport.encodeReviewStates(
                reviewSnapshot.states,
            ),
            MigrationSections.REVIEW_EVENTS to MigrationReviewExport.encodeReviewEvents(
                reviewSnapshot.events,
            ),
            MigrationSections.GRAMMAR_PACKS to encodeLegacyGrammarPacks(grammarSnapshot.packs),
            MigrationSections.AUDIO_FILES to MigrationAudioExport.encodeAudioFiles(emptyList()),
            MigrationSections.USER_CONTENT to MigrationUserContentExport.encodeUserContent(
                userSnapshot.entries,
            ),
            MigrationSections.LANGUAGE_PACKS to MigrationLexemeExport.encodeLanguagePacks(
                lexemeSnapshot.languagePacks,
            ),
        )
        assertEquals(MigrationSections.ALL_V1, sections.keys.toList())
        val summary = MigrationDataSummary.fromSections(
            sections,
            MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION,
        ) ?: throw AssertionError("legacy export sections are not arrays")
        val packageValue = MigrationPackage(
            manifest = MigrationManifest(
                exportedAt = 1_700_009_000_000L,
                appVersionName = "1.10.0-legacy-fixture",
                appVersionCode = 1_100L,
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary,
                mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
                schemaVersion = MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION,
            ),
            sections = sections,
        )
        return requireNotNull(
            (MigrationManifestCodec.encode(packageValue) as? MigrationPackageEncode.Valid)?.text,
        ).toByteArray(Charsets.UTF_8)
    }

    private fun encodeLegacyTracks(tracks: List<ExportedTrack>): String = Json.write(
        JsonValue.Arr(tracks.map { track ->
            JsonValue.Obj(
                linkedMapOf(
                    "externalUuid" to JsonValue.Str(track.externalUuid),
                    "title" to track.title.asJson(),
                    "artist" to track.artist.asJson(),
                    "durationMs" to track.durationMs.asJson(),
                    "primaryLanguage" to track.primaryLanguage.asJson(),
                    "isMixedLanguage" to JsonValue.Bool(track.isMixedLanguage),
                    "sourceFingerprint" to JsonValue.Str(track.sourceFingerprint),
                    "createdAt" to JsonValue.Num(track.createdAt),
                    "mediaSources" to JsonValue.Arr(track.mediaSources.map { source ->
                        JsonValue.Obj(
                            linkedMapOf(
                                "sourceKind" to JsonValue.Str(source.sourceKind),
                                "locator" to JsonValue.Obj(
                                    linkedMapOf(
                                        "value" to JsonValue.Str(source.locator.value),
                                        "locatorKind" to JsonValue.Str(source.locator.locatorKind),
                                        "portable" to JsonValue.Bool(source.locator.portable),
                                        "relinkRequired" to JsonValue.Bool(source.locator.relinkRequired),
                                        "note" to JsonValue.Str(source.locator.note),
                                    ),
                                ),
                                "healthState" to JsonValue.Str(source.healthState),
                                "permissionState" to JsonValue.Str(source.permissionState),
                                "permissionDetail" to source.permissionDetail.asJson(),
                                "createdAt" to JsonValue.Num(source.createdAt),
                            ),
                        )
                    }),
                ),
            )
        }),
    )

    private fun encodeLegacyLines(lines: List<ExportedLyricLine>): String = Json.write(
        JsonValue.Arr(lines.map { line ->
            JsonValue.Obj(
                linkedMapOf(
                    "trackUuid" to JsonValue.Str(line.trackUuid),
                    "lineKey" to JsonValue.Str(line.lineKey),
                    "language" to line.language.asJson(),
                    "lineOrder" to JsonValue.Num(line.lineOrder.toLong()),
                    "rawText" to JsonValue.Str(line.rawText),
                    "rawStartTimeMs" to JsonValue.Num(line.rawStartTimeMs),
                    "rawEndTimeMs" to line.rawEndTimeMs.asJson(),
                    "rawLineNumber" to JsonValue.Num(line.rawLineNumber.toLong()),
                    "normalizedText" to JsonValue.Str(line.normalizedText),
                    "startTimeMs" to JsonValue.Num(line.startTimeMs),
                    "endTimeMs" to JsonValue.Num(line.endTimeMs),
                    "timingSource" to JsonValue.Str(line.timingSource),
                    "validityState" to JsonValue.Str(line.validityState),
                    "inlineTimingMs" to line.inlineTimingMs.asJson(),
                ),
            )
        }),
    )

    private fun encodeLegacyOccurrences(
        occurrences: List<ExportedOccurrence>,
    ): String = Json.write(
        JsonValue.Arr(occurrences.map { occurrence ->
            JsonValue.Obj(
                linkedMapOf(
                    "lexemeUuid" to JsonValue.Str(occurrence.lexemeUuid),
                    "trackUuid" to JsonValue.Str(occurrence.trackUuid),
                    "lineKey" to JsonValue.Str(occurrence.lineKey),
                    "language" to JsonValue.Str(occurrence.language),
                    "surface" to JsonValue.Str(occurrence.surface),
                    "utf16Start" to JsonValue.Num(occurrence.utf16Start.toLong()),
                    "utf16End" to JsonValue.Num(occurrence.utf16End.toLong()),
                    "contextualMeaning" to occurrence.contextualMeaning.asJson(),
                    "provenance" to occurrence.provenance.asJson(),
                    "createdAt" to JsonValue.Num(occurrence.createdAt),
                ),
            )
        }),
    )

    private fun encodeLegacyGrammarPacks(packs: List<ExportedGrammarPack>): String = Json.write(
        JsonValue.Arr(packs.map { pack ->
            val metadata = pack.metadata
            JsonValue.Obj(
                linkedMapOf(
                    "trackExternalUuid" to JsonValue.Str(metadata.trackExternalUuid),
                    "schemaVersion" to JsonValue.Num(metadata.schemaVersion.toLong()),
                    "source" to JsonValue.Str(metadata.source),
                    "model" to metadata.model.asJson(),
                    "promptVersion" to metadata.promptVersion.asJson(),
                    "explanationLanguage" to metadata.explanationLanguage.asJson(),
                    "lyricsFingerprint" to JsonValue.Str(metadata.lyricsFingerprint),
                    "trackFingerprint" to JsonValue.Str(metadata.trackFingerprint),
                    "primaryLanguage" to metadata.primaryLanguage.asJson(),
                    "batchIndex" to metadata.batchIndex?.toLong().asJson(),
                    "batchTotal" to metadata.batchTotal?.toLong().asJson(),
                    "packGeneratedAt" to metadata.packGeneratedAt.asJson(),
                    "importedAt" to JsonValue.Num(metadata.importedAt),
                    "stateAtExport" to JsonValue.Str(pack.stateAtExport),
                    "lines" to JsonValue.Arr(pack.lines.map { line ->
                        JsonValue.Obj(
                            linkedMapOf(
                                "lineKey" to JsonValue.Str(line.lineKey),
                                "lineOrder" to JsonValue.Num(line.lineOrder.toLong()),
                                "text" to line.text.asJson(),
                                "textHash" to line.textHash.asJson(),
                                "language" to line.language.asJson(),
                                "points" to JsonValue.Arr(line.points.map { point ->
                                    JsonValue.Obj(
                                        linkedMapOf(
                                            "type" to JsonValue.Str(point.type),
                                            "quote" to JsonValue.Str(point.quote),
                                            "explanation" to JsonValue.Str(point.explanation),
                                            "order" to JsonValue.Num(point.order.toLong()),
                                            "pointKey" to JsonValue.Str(point.pointKey),
                                        ),
                                    )
                                }),
                            ),
                        )
                    }),
                    "hiddenPointKeys" to JsonValue.Arr(pack.hiddenPointKeys.map { hidden ->
                        JsonValue.Obj(
                            linkedMapOf(
                                "lineKey" to JsonValue.Str(hidden.lineKey),
                                "pointKey" to JsonValue.Str(hidden.pointKey),
                            ),
                        )
                    }),
                ),
            )
        }),
    )

    private fun seedPopulatedV13(name: String) {
        val path = context.getDatabasePath(name)
        path.parentFile?.mkdirs()
        if (path.exists()) assertTrue(path.delete())
        val db = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            LegacySchemaFixtures.createV13(db)
            db.execSQL(
                "INSERT INTO tracks (id, externalUuid, title, artist, durationMs, primaryLanguage, " +
                    "isMixedLanguage, sourceFingerprint, createdAt) VALUES " +
                    "(7, '$TRACK_A', 'Legacy A', 'Artist A', 60000, 'en', 0, 'fp-song-a', 10)," +
                    "(8, '$TRACK_B', 'Legacy B', 'Artist B', 30000, NULL, 1, 'fp-song-b', 11)",
            )
            db.execSQL(
                "INSERT INTO media_sources (id, trackId, sourceKind, locator, healthState, " +
                    "permissionState, permissionDetail, createdAt) VALUES " +
                    "(4, 7, 'LOCAL_FILE', 'content://legacy/song-a', 'HEALTHY', 'PERSISTED', NULL, 12)",
            )
            db.execSQL(
                "INSERT INTO lyric_lines (id, trackId, lineOrder, rawStartTimeMs, rawEndTimeMs, " +
                    "rawLineNumber, rawText, startTimeMs, endTimeMs, timingSource, normalizedText, " +
                    "language, inlineTimingMs, validityState, lineKey) VALUES " +
                    "(11, 7, 1, 12000, NULL, 2, '[00:12.00]Go go', 12000, 15000, 'DERIVED', " +
                    "'Go go', 'en', '[12000,13000]', 'VALID', '$LINE_A')," +
                    "(12, 7, 2, 15000, 18000, 3, '[00:15.00]Go go', 15000, 18000, 'DERIVED', " +
                    "'Go go', 'en', NULL, 'VALID', '$LINE_B')",
            )
            db.execSQL(
                "INSERT INTO lexemes (id, externalUuid, language, normalizedForm, displayForm, " +
                    "partOfSpeech, ipa, reading, baseMeaning, meaningSource, createdAt) VALUES " +
                    "(13, '$LEXEME', 'en', 'go', 'go', 'verb', '/ɡoʊ/', NULL, '去', 'DICTIONARY', 12)",
            )
            db.execSQL(
                "INSERT INTO occurrences (id, lexemeId, lyricLineId, language, surface, utf16Start, " +
                    "utf16End, contextualMeaning, provenance, createdAt) VALUES " +
                    "(14, 13, 11, 'en', 'Go', 0, 2, '去', 'DICTIONARY', 12)," +
                    "(15, 13, 12, 'en', 'Go', 0, 2, NULL, NULL, 13)",
            )
            db.execSQL(
                "INSERT INTO user_lexeme_content (lexemeId, note, familiarity, hidden, updatedAt) " +
                    "VALUES (13, '歌词笔记', 'KNOWN', 1, 20)",
            )
            db.execSQL(
                "INSERT INTO tags (tagId, name, createdAt) VALUES (21, 'grammar', 20), (22, 'review', 20)",
            )
            db.execSQL("INSERT INTO lexeme_tags (lexemeId, tagId) VALUES (13, 21), (13, 22)")
            db.execSQL(
                "INSERT INTO user_overrides (overrideId, lexemeId, field, value, updatedAt) VALUES " +
                    "(31, 13, '${UserOverrideField.MEANING.storageKey}', '去（覆盖）', 21)",
            )
            db.execSQL(
                "INSERT INTO review_states (lexemeId, lastRating, lastReviewedAt, dueAt, " +
                    "reviewCount, updatedAt) VALUES (13, 'KNOW', 30, 100, 2, 30)",
            )
            db.execSQL(
                "INSERT INTO review_events (id, externalUuid, lexemeId, initialRating, finalRating, " +
                    "wasRerated, detailOpened, occurredAt, responseTimeMs, schedulerVersion) VALUES " +
                    "(41, 'legacy-event-1', 13, 'FUZZY', 'KNOW', 0, 1, 30, 350, 'legacy')",
            )
            db.execSQL(
                "INSERT INTO language_packs (language, version, sizeBytes, license, " +
                    "installationState, updatedAt) VALUES " +
                    "('en', '1.0.0-core', 16384, 'CC0-1.0', 'INSTALLED', 12)," +
                    "('ja', '0.0.1-placeholder', 0, 'placeholder', 'MISSING', 12)",
            )
            db.execSQL(
                "INSERT INTO grammar_packs (id, trackExternalUuid, schemaVersion, source, model, " +
                    "promptVersion, explanationLanguage, lyricsFingerprint, trackFingerprint, " +
                    "primaryLanguage, batchIndex, batchTotal, packGeneratedAt, importedAt) VALUES " +
                    "(51, '$TRACK_A', 1, 'external-llm-request', NULL, NULL, 'zh', " +
                    "'legacy-lyrics-fp-a', 'fp-song-a', 'en', 1, 1, NULL, 40)," +
                    "(61, '$TRACK_B', 2, 'external-llm-request', 'model-b', 'prompt-v2', 'zh', " +
                    "'legacy-lyrics-fp-b', 'fp-song-b', NULL, NULL, NULL, NULL, 42)",
            )
            db.execSQL(
                "INSERT INTO grammar_pack_lines (id, packId, lineKey, lineOrder, text, textHash, " +
                    "language) VALUES (52, 51, '$LINE_A', 1, 'Go go', NULL, 'en')",
            )
            db.execSQL(
                "INSERT INTO grammar_pack_points (id, lineId, type, quote, explanation, `order`, " +
                    "pointKey) VALUES (53, 52, 'tense', 'Go', '动词时态说明', 1, '$POINT_KEY_1')",
            )
            db.execSQL(
                "INSERT INTO hidden_grammar_points (id, trackExternalUuid, lineKey, pointKey, createdAt) " +
                    "VALUES (54, '$TRACK_A', '$LINE_A', '$POINT_KEY_1', 41)," +
                    "(55, '$TRACK_A', '$LINE_B', '$STALE_POINT_KEY', 42)",
            )
            db.version = 13
        } finally {
            db.close()
        }
    }

    private fun logicalSnapshot(
        database: LyricAutopsyDatabase,
        trackA: String,
        trackB: String,
        lexeme: String,
    ): Map<String, List<List<String?>>> {
        val db = database.openHelper.readableDatabase
        fun rows(sql: String, vararg args: String): List<List<String?>> =
            queryRows(db, sql, *args)
        val trackSql = "IN (?, ?)"
        val lexemeSql = "IN (?)"
        return linkedMapOf(
            "tracks" to rows(
                "SELECT externalUuid, title, artist, durationMs, primaryLanguage, isMixedLanguage, " +
                    "sourceFingerprint, createdAt FROM tracks WHERE externalUuid $trackSql ORDER BY externalUuid",
                trackA, trackB,
            ),
            "versions" to rows(
                "SELECT t.externalUuid, v.versionUuid, v.displayName, v.fileName, v.primaryLanguage, " +
                    "v.isMixedLanguage, v.splitRule, v.separator, v.contentFingerprint, v.createdAt, " +
                    "s.activeVersionUuid, s.showTranslations FROM lyric_versions v " +
                    "JOIN tracks t ON t.id = v.trackId JOIN track_lyric_state s ON s.trackId = t.id " +
                    "WHERE t.externalUuid $trackSql ORDER BY t.externalUuid, v.versionUuid",
                trackA, trackB,
            ),
            "lines" to rows(
                "SELECT t.externalUuid, ll.versionUuid, ll.lineOrder, ll.rawStartTimeMs, ll.rawEndTimeMs, " +
                    "ll.rawLineNumber, ll.rawText, ll.startTimeMs, ll.endTimeMs, ll.timingSource, " +
                    "ll.normalizedText, ll.language, ll.inlineTimingMs, ll.validityState, ll.lineKey, " +
                    "ll.translationText, ll.translationRow, ll.inlineRangesJson FROM lyric_lines ll " +
                    "JOIN tracks t ON t.id = ll.trackId WHERE t.externalUuid $trackSql " +
                    "ORDER BY t.externalUuid, ll.lineOrder, ll.lineKey",
                trackA, trackB,
            ),
            "occurrences" to rows(
                "SELECT t.externalUuid, l.externalUuid, ll.lineKey, o.language, o.surface, " +
                    "o.utf16Start, o.utf16End, o.contextualMeaning, o.provenance, o.createdAt " +
                    "FROM occurrences o JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
                    "JOIN tracks t ON t.id = ll.trackId JOIN lexemes l ON l.id = o.lexemeId " +
                    "WHERE t.externalUuid $trackSql ORDER BY t.externalUuid, l.externalUuid, " +
                    "ll.lineKey, o.utf16Start",
                trackA, trackB,
            ),
            "lexemes" to rows(
                "SELECT externalUuid, language, normalizedForm, displayForm, partOfSpeech, ipa, " +
                    "reading, baseMeaning, meaningSource, createdAt FROM lexemes " +
                    "WHERE externalUuid $lexemeSql ORDER BY externalUuid",
                lexeme,
            ),
            "user_content" to rows(
                "SELECT l.externalUuid, c.note, c.familiarity, c.hidden, c.updatedAt " +
                    "FROM user_lexeme_content c JOIN lexemes l ON l.id = c.lexemeId " +
                    "WHERE l.externalUuid $lexemeSql ORDER BY l.externalUuid",
                lexeme,
            ),
            "tags" to rows(
                "SELECT l.externalUuid, t.name FROM lexeme_tags lt " +
                    "JOIN lexemes l ON l.id = lt.lexemeId JOIN tags t ON t.tagId = lt.tagId " +
                    "WHERE l.externalUuid $lexemeSql ORDER BY l.externalUuid, t.name",
                lexeme,
            ),
            "overrides" to rows(
                "SELECT l.externalUuid, o.field, o.value, o.updatedAt FROM user_overrides o " +
                    "JOIN lexemes l ON l.id = o.lexemeId WHERE l.externalUuid $lexemeSql " +
                    "ORDER BY l.externalUuid, o.field",
                lexeme,
            ),
            "review_states" to rows(
                "SELECT l.externalUuid, s.lastRating, s.lastReviewedAt, s.dueAt, s.reviewCount, " +
                    "s.updatedAt FROM review_states s JOIN lexemes l ON l.id = s.lexemeId " +
                    "WHERE l.externalUuid $lexemeSql ORDER BY l.externalUuid",
                lexeme,
            ),
            "review_events" to rows(
                "SELECT l.externalUuid, e.externalUuid, e.initialRating, e.finalRating, " +
                    "e.wasRerated, e.detailOpened, e.occurredAt, e.responseTimeMs, e.schedulerVersion " +
                    "FROM review_events e JOIN lexemes l ON l.id = e.lexemeId " +
                    "WHERE l.externalUuid $lexemeSql ORDER BY l.externalUuid, e.externalUuid",
                lexeme,
            ),
            "grammar_packs" to rows(
                "SELECT trackExternalUuid, versionUuid, schemaVersion, source, model, promptVersion, " +
                    "explanationLanguage, lyricsFingerprint, trackFingerprint, primaryLanguage, " +
                    "batchIndex, batchTotal, packGeneratedAt, importedAt FROM grammar_packs " +
                    "WHERE trackExternalUuid $trackSql ORDER BY trackExternalUuid, versionUuid",
                trackA, trackB,
            ),
            "grammar_lines" to rows(
                "SELECT gp.trackExternalUuid, gp.versionUuid, gpl.lineKey, gpl.lineOrder, gpl.text, " +
                    "gpl.textHash, gpl.language FROM grammar_pack_lines gpl " +
                    "JOIN grammar_packs gp ON gp.id = gpl.packId " +
                    "WHERE gp.trackExternalUuid $trackSql ORDER BY gp.trackExternalUuid, gpl.lineKey",
                trackA, trackB,
            ),
            "grammar_points" to rows(
                "SELECT gp.trackExternalUuid, gp.versionUuid, gpl.lineKey, gpp.type, gpp.quote, " +
                    "gpp.explanation, gpp.`order`, gpp.pointKey FROM grammar_pack_points gpp " +
                    "JOIN grammar_pack_lines gpl ON gpl.id = gpp.lineId " +
                    "JOIN grammar_packs gp ON gp.id = gpl.packId " +
                    "WHERE gp.trackExternalUuid $trackSql ORDER BY gp.trackExternalUuid, " +
                    "gpl.lineKey, gpp.`order`, gpp.pointKey",
                trackA, trackB,
            ),
            "hidden_markers" to rows(
                "SELECT trackExternalUuid, versionUuid, lineKey, pointKey FROM hidden_grammar_points " +
                    "WHERE trackExternalUuid $trackSql ORDER BY trackExternalUuid, versionUuid, " +
                    "lineKey, pointKey",
                trackA, trackB,
            ),
            "language_packs" to rows(
                "SELECT language, version, sizeBytes, license, installationState, updatedAt " +
                    "FROM language_packs ORDER BY language",
            ),
            "media_identity" to rows(
                "SELECT t.externalUuid, ms.sourceKind, ms.locator, ms.createdAt " +
                    "FROM media_sources ms JOIN tracks t ON t.id = ms.trackId " +
                    "WHERE t.externalUuid $trackSql ORDER BY t.externalUuid, ms.createdAt",
                trackA, trackB,
            ),
        )
    }

    private fun localIdSummary(database: LyricAutopsyDatabase): Map<String, String> {
        val db = database.openHelper.readableDatabase
        val tracks = queryRows(
            db,
            "SELECT id, externalUuid FROM tracks WHERE externalUuid IN (?, ?) ORDER BY externalUuid",
            TRACK_A, TRACK_B,
        ).map { it[0].orEmpty() }
        val lines = queryRows(
            db,
            "SELECT ll.id FROM lyric_lines ll JOIN tracks t ON t.id = ll.trackId " +
                "WHERE t.externalUuid IN (?, ?) ORDER BY t.externalUuid, ll.lineOrder, ll.lineKey",
            TRACK_A, TRACK_B,
        ).map { it[0].orEmpty() }
        val versions = queryRows(
            db,
            "SELECT v.versionUuid FROM lyric_versions v JOIN tracks t ON t.id = v.trackId " +
                "WHERE t.externalUuid IN (?, ?) ORDER BY t.externalUuid",
            TRACK_A, TRACK_B,
        ).map { it[0].orEmpty() }
        val lexemes = queryRows(
            db,
            "SELECT id FROM lexemes WHERE externalUuid = ? ORDER BY id",
            LEXEME,
        ).map { it[0].orEmpty() }
        val occurrences = queryRows(
            db,
            "SELECT o.id FROM occurrences o JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
                "JOIN tracks t ON t.id = ll.trackId WHERE t.externalUuid IN (?, ?) ORDER BY o.id",
            TRACK_A, TRACK_B,
        ).map { it[0].orEmpty() }
        val packs = queryRows(
            db,
            "SELECT gp.id FROM grammar_packs gp WHERE gp.trackExternalUuid IN (?, ?) " +
                "ORDER BY gp.trackExternalUuid",
            TRACK_A, TRACK_B,
        ).map { it[0].orEmpty() }
        return linkedMapOf(
            "tracks" to tracks.joinToString(","),
            "lines" to lines.joinToString(","),
            "lexemes" to lexemes.joinToString(","),
            "occurrences" to occurrences.joinToString(","),
            "packs" to packs.joinToString(","),
            "versions" to versions.joinToString(","),
        )
    }

    private fun queryRows(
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

    private fun deleteDatabase(name: String) {
        val dbPath = context.getDatabasePath(name)
        dbPath.delete()
        File(dbPath.path + "-wal").delete()
        File(dbPath.path + "-shm").delete()
        File(dbPath.path + "-journal").delete()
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

    private fun validPackedPackage(): ByteArray {
        val audioBytes = "legacy audio".toByteArray(Charsets.UTF_8)
        val audioEntry = "audio/$TRACK_A.mp3"
        val locator = MigrationTrackExport.exportedLocator("content://fixture/audio/a")
        val sections = LinkedHashMap<String, String>().apply {
            put(
                MigrationSections.TRACKS,
                MigrationTrackExport.encodeTracks(
                    listOf(
                        ExportedTrack(
                            externalUuid = TRACK_A,
                            title = "Legacy Song",
                            artist = "Artist",
                            durationMs = 120_000L,
                            primaryLanguage = "en",
                            isMixedLanguage = false,
                            sourceFingerprint = "fp-$TRACK_A",
                            createdAt = 10L,
                            mediaSources = listOf(
                                ExportedMediaSource(
                                    sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                                    locator = locator,
                                    healthState = MediaHealthState.HEALTHY.storageKey,
                                    permissionState = "persisted",
                                    permissionDetail = null,
                                    createdAt = 10L,
                                ),
                            ),
                        ),
                    ),
                ),
            )
            put(
                MigrationSections.LYRIC_LINES,
                MigrationTrackExport.encodeLyricLines(
                    listOf(
                        ExportedLyricLine(
                            trackUuid = TRACK_A,
                            lineKey = LINE_A,
                            language = "en",
                            lineOrder = 1,
                            rawText = "[00:12.00]Linger now",
                            rawStartTimeMs = 12_000L,
                            rawEndTimeMs = null,
                            rawLineNumber = 1,
                            normalizedText = "Linger now",
                            startTimeMs = 12_000L,
                            endTimeMs = 14_000L,
                            timingSource = "DERIVED",
                            validityState = "VALID",
                            inlineTimingMs = null,
                        ),
                    ),
                ),
            )
            put(
                MigrationSections.LEXEMES,
                MigrationLexemeExport.encodeLexemes(
                    listOf(
                        ExportedLexeme(
                            externalUuid = LEXEME,
                            language = "en",
                            normalizedForm = "linger",
                            displayForm = "linger",
                            partOfSpeech = "verb",
                            ipa = null,
                            reading = null,
                            baseMeaning = "停留",
                            meaningSource = "DICTIONARY",
                            createdAt = 10L,
                        ),
                    ),
                ),
            )
            put(
                MigrationSections.OCCURRENCES,
                MigrationLexemeExport.encodeOccurrences(
                    listOf(
                        ExportedOccurrence(
                            lexemeUuid = LEXEME,
                            trackUuid = TRACK_A,
                            lineKey = LINE_A,
                            language = "en",
                            surface = "Linger",
                            utf16Start = 0,
                            utf16End = 6,
                            contextualMeaning = null,
                            provenance = null,
                            createdAt = 10L,
                        ),
                    ),
                ),
            )
            put(MigrationSections.REVIEW_STATES, MigrationReviewExport.encodeReviewStates(emptyList()))
            put(MigrationSections.REVIEW_EVENTS, MigrationReviewExport.encodeReviewEvents(emptyList()))
            put(MigrationSections.GRAMMAR_PACKS, MigrationGrammarExport.encodeGrammarPacks(emptyList()))
            put(
                MigrationSections.USER_CONTENT,
                MigrationUserContentExport.encodeUserContent(emptyList()),
            )
            put(
                MigrationSections.AUDIO_FILES,
                MigrationAudioExport.encodeAudioFiles(
                    listOf(
                        ExportedAudioFile(
                            trackUuid = TRACK_A,
                            sourceLocator = locator,
                            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                            originalFileName = "song.mp3",
                            entryName = audioEntry,
                            byteSize = audioBytes.size.toLong(),
                            sha256 = MigrationChecksums.sha256("legacy audio"),
                            status = MigrationAudioExport.INCLUDED,
                            reason = null,
                        ),
                    ),
                ),
            )
            put(MigrationSections.LANGUAGE_PACKS, MigrationLexemeExport.encodeLanguagePacks(emptyList()))
        }
        val summary = MigrationDataSummary.fromSections(
            sections,
            MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION,
        ) ?: throw AssertionError("fixture sections are not arrays")
        val text = requireNotNull(
            (MigrationManifestCodec.encode(
                MigrationPackage(
                    manifest = MigrationManifest(
                        exportedAt = 1_700_009_000_000L,
                        appVersionName = "1.10.0-legacy-fixture",
                        appVersionCode = 1_100L,
                        checksums = MigrationChecksums.compute(sections),
                        dataSummary = summary,
                        mediaPolicy = MigrationMediaPolicy.WITH_AUDIO,
                        schemaVersion = MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION,
                    ),
                    sections = sections,
                ),
            ) as? MigrationPackageEncode.Valid)?.text,
        )
        return ByteArrayOutputStream().use { output ->
            MigrationPackageContainer.write(
                output = output,
                manifestText = text,
                audio = listOf(audioEntry to audioBytes),
            )
            output.toByteArray()
        }
    }

    private companion object {
        const val TRACK_A = "legacy-song-a"
        const val TRACK_B = "legacy-song-b"
        const val LEXEME = "legacy-lexeme-go"
        const val LINE_A = "en|Go go|1"
        const val LINE_B = "en|Go go|2"
        val POINT_KEY_1 = grammarPointKey(LINE_A, "tense", "Go", 1)
        val STALE_POINT_KEY = grammarPointKey(LINE_B, "tense", "Go", 1)
    }
}
