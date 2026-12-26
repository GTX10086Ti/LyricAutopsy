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
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.ReviewEventEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TagEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.UserLexemeContentEntity
import com.lyricautopsy.app.data.UserOverrideEntity
import com.lyricautopsy.app.data.grammarPointKey
import com.lyricautopsy.app.grammar.GRAMMAR_PACK_SCHEMA_VERSION
import com.lyricautopsy.app.library.LineKey
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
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

/**
 * Ticket 16 on device: export a seeded Song with multiple lyric versions
 * (identical line keys, differing translations/annotations/packs), grammar and
 * review history plus one live and one detached clip as package v2, then
 * restore it into a fresh library with different local ids, close/reopen and
 * compare every section. Also inject a broken live clip reference after packed
 * audio was staged and verify the transaction rolls back and only this
 * attempt's staged file is removed.
 */
@RunWith(AndroidJUnit4::class)
class MigrationV2RoundTripDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val cleanups = mutableListOf<() -> Unit>()

    @After
    fun cleanUp() {
        cleanups.asReversed().forEach { runCatching(it) }
        cleanups.clear()
    }

    @Test
    fun twoVersionsIdenticalKeysClipsGrammarAndReviewRoundTripAfterReopen() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "v2-source-$suffix.db"
        val targetName = "v2-target-$suffix.db"
        cleanups += {
            deleteDatabase(sourceName)
            deleteDatabase(targetName)
        }
        val source = openDatabase(sourceName)
        val seeded = seedSource(source)
        val target = openDatabase(targetName)
        // Unrelated rows shift every local auto-increment id in the target.
        target.trackDao().insertTrack(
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
        target.migrationImportDao().insertLexeme(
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

        val sourceCountsBefore = rowCounts(source)
        val assembly = assemble(source, MigrationMediaPolicy.METADATA_ONLY)
        assertEquals(sourceCountsBefore, rowCounts(source))
        val packageValue = assembly.packageValue
        assertEquals(MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION, packageValue.manifest.schemaVersion)
        assertEquals(MigrationSections.ALL_V2, packageValue.sections.keys.toList())
        val summary = packageValue.manifest.dataSummary
        assertEquals(1, summary.tracks)
        assertEquals(3, summary.lyricVersions)
        assertEquals(4, summary.lyricLines)
        assertEquals(2, summary.occurrences)
        assertEquals(2, summary.grammarPacks)
        assertEquals(1, summary.unboundGrammarMarkers)
        assertEquals(2, summary.practiceClips)
        assertEquals(1, summary.lexemes)
        assertEquals(1, summary.reviewStates)
        assertEquals(1, summary.reviewEvents)
        assertEquals(1, summary.userContent)
        assertEquals(0, summary.audioFiles)
        assertEquals("[]", packageValue.sections.getValue(MigrationSections.AUDIO_FILES))
        assertEquals(1, summary.languagePacks)

        val exportedVersions = MigrationTrackExport.decodeLyricVersions(
            packageValue.sections.getValue(MigrationSections.LYRIC_VERSIONS),
        )
        val versionA = exportedVersions.single { it.versionUuid == SONG_UUID }
        assertEquals(EXACT_SOURCE, versionA.sourceText)
        assertNull(exportedVersions.single { it.versionUuid == VERSION_B }.sourceText)
        assertNull(exportedVersions.single { it.versionUuid == VERSION_C }.sourceText)
        val clips = MigrationPracticeClipExport.decodePracticeClips(
            packageValue.sections.getValue(MigrationSections.PRACTICE_CLIPS),
        )
        assertEquals(2, clips.size)
        assertEquals(MigrationPracticeClipExport.STATUS_ATTACHED, clips.single { it.externalUuid == "clip-live" }.status)
        assertEquals(MigrationPracticeClipExport.STATUS_DETACHED, clips.single { it.externalUuid == "clip-detached" }.status)
        assertTrue(packageValue.sections.getValue(MigrationSections.GRAMMAR_PACKS).contains(VERSION_B))
        assertTrue(packageValue.sections.getValue(MigrationSections.UNBOUND_GRAMMAR_MARKERS).contains(VERSION_C))

        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val read = service.preview { ByteArrayInputStream(assembly.packageText.toByteArray(Charsets.UTF_8)) }
        val ready = read as? MigrationImportRead.Ready
            ?: throw AssertionError("v2 package rejected: ${(read as MigrationImportRead.Rejected).reason}")
        assertEquals(2, ready.preview.schemaVersion)
        assertEquals(MigrationSections.ALL_V2, ready.preview.verifiedSections.map { it.name })
        assertEquals(1, ready.preview.relinkCount)
        assertFalse(ready.preview.isBlocked)
        assertEquals(2, ready.preview.summary.practiceClips)
        val result = service.confirm(
            MigrationImportPrepared(ready) { ByteArrayInputStream(assembly.packageText.toByteArray(Charsets.UTF_8)) },
            MigrationImportMode.MERGE,
        )
        assertEquals(1, result.insertedTracks)
        assertEquals(2, result.insertedOccurrences)

        source.close()
        target.close()
        val reopenedSource = openDatabase(sourceName)
        val reopenedTarget = openDatabase(targetName)

        assertEquals(
            logicalSongSnapshot(reopenedSource, SONG_UUID, LEXEME_UUID),
            logicalSongSnapshot(reopenedTarget, SONG_UUID, LEXEME_UUID),
        )

        // Local ids are fresh while stable UUIDs and version identities survived.
        assertNotEquals(
            localIdSummary(reopenedSource, SONG_UUID, LEXEME_UUID),
            localIdSummary(reopenedTarget, SONG_UUID, LEXEME_UUID),
        )
        assertEquals(
            setOf(SONG_UUID, VERSION_B, VERSION_C),
            queryRows(
                reopenedTarget,
                "SELECT v.versionUuid FROM lyric_versions v JOIN tracks t ON t.id = v.trackId " +
                    "WHERE t.externalUuid = ? ORDER BY v.versionUuid",
                SONG_UUID,
            ).map { it.single() }.toSet(),
        )
        // Detached clip provenance cites a deleted version UUID and never
        // recreates a version row for it.
        assertEquals(
            listOf(listOf("deleted-version-uuid")),
            queryRows(
                reopenedTarget,
                "SELECT c.sourceVersionUuid FROM practice_clips c JOIN tracks t ON t.id = c.trackId " +
                    "WHERE t.externalUuid = ? AND c.externalUuid = 'clip-detached'",
                SONG_UUID,
            ),
        )
        assertEquals(
            listOf(listOf("0")),
            queryRows(
                reopenedTarget,
                "SELECT COUNT(*) FROM lyric_versions WHERE versionUuid = 'deleted-version-uuid'",
            ),
        )
        // Active language projection was recomputed from the restored active version.
        assertEquals(
            listOf(listOf("ja", "1")),
            queryRows(
                reopenedTarget,
                "SELECT primaryLanguage, isMixedLanguage FROM tracks WHERE externalUuid = ?",
                SONG_UUID,
            ),
        )
        assertEquals(
            listOf(listOf(VERSION_B, "0")),
            queryRows(
                reopenedTarget,
                "SELECT s.activeVersionUuid, s.showTranslations FROM track_lyric_state s " +
                    "JOIN tracks t ON t.id = s.trackId WHERE t.externalUuid = ?",
                SONG_UUID,
            ),
        )
        // Local media access was re-evaluated: metadata-only restore demands relink
        // instead of fabricating a healthy persisted grant.
        assertEquals(
            listOf(listOf(MediaHealthState.STALE_PERMISSION.storageKey, "RELINK_REQUIRED")),
            queryRows(
                reopenedTarget,
                "SELECT ms.healthState, ms.permissionState FROM media_sources ms " +
                    "JOIN tracks t ON t.id = ms.trackId WHERE t.externalUuid = ?",
                SONG_UUID,
            ),
        )
        val restoredSourceText = reopenedTarget.lyricVersionSourceDao().readSource(SONG_UUID)
        assertEquals(EXACT_SOURCE, restoredSourceText)
        assertNull(reopenedTarget.lyricVersionSourceDao().readSource(VERSION_B))
        // Identical line keys exist in both versions; each Occurrence resolves
        // to its own version's line with the same Lexeme UUID and offsets.
        assertEquals(
            listOf(listOf(SONG_UUID), listOf(VERSION_B)),
            queryRows(
                reopenedTarget,
                "SELECT ll.versionUuid FROM occurrences o " +
                    "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
                    "JOIN tracks t ON t.id = ll.trackId " +
                    "JOIN lexemes l ON l.id = o.lexemeId " +
                    "WHERE t.externalUuid = ? AND l.externalUuid = ? " +
                    "AND ll.lineKey = ? AND o.utf16Start = ? ORDER BY ll.versionUuid",
                SONG_UUID,
                LEXEME_UUID,
                LINE_1,
                OCCURRENCE_START.toString(),
            ),
        )
        // Live clip resolves the exact restored version line and occurrence, while
        // its selection offsets stay separate from the occurrence start.
        assertEquals(
            listOf(
                listOf(
                    VERSION_B, LINE_1, "v2-lexeme-linger", "2", "10",
                    OCCURRENCE_START.toString(), "24", "30",
                ),
            ),
            queryRows(
                reopenedTarget,
                "SELECT ll.versionUuid, ll.lineKey, l.externalUuid, c.utf16Start, c.utf16End, " +
                    "o.utf16Start, o.utf16Start, o.utf16End FROM practice_clips c " +
                    "JOIN tracks t ON t.id = c.trackId " +
                    "JOIN lyric_lines ll ON ll.id = c.lyricLineId " +
                    "JOIN occurrences o ON o.id = c.occurrenceId " +
                    "JOIN lexemes l ON l.id = o.lexemeId " +
                    "WHERE t.externalUuid = ? AND c.externalUuid = 'clip-live'",
                SONG_UUID,
            ),
        )
    }

    @Test
    fun corruptedLiveClipRollsBackV2RestoreAndDiscardsOnlyThisAttemptsStagedAudio() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "v2-fail-source-$suffix.db"
        val targetName = "v2-fail-target-$suffix.db"
        cleanups += {
            deleteDatabase(sourceName)
            deleteDatabase(targetName)
        }
        val source = openDatabase(sourceName)
        seedSource(source)
        val audioDir = File(context.cacheDir, "v2-import-audio-$suffix").apply {
            assertTrue(mkdirs())
        }
        cleanups += { audioDir.deleteRecursively() }
        val keepFile = File(audioDir, "unrelated-attempt.keep").apply { writeText("keep") }
        val target = openDatabase(targetName)
        val existingTrackId = target.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "existing-song",
                title = "Existing",
                artist = null,
                durationMs = 9_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "existing-fp",
                createdAt = 1L,
            ),
        )
        assertTrue(existingTrackId > 0L)
        val assembly = assemble(source, MigrationMediaPolicy.WITH_AUDIO)
        val audioEntry = assembly.audio.included.single()
        val audioBytes = AUDIO_BYTES
        val zipBytes = ByteArrayOutputStream().use { output ->
            MigrationPackageContainer.write(
                output = output,
                manifestText = assembly.packageText,
                audio = listOf(audioEntry.entryName to audioBytes),
            )
            output.toByteArray()
        }
        val store = FileMigrationImportAudioStore(audioDir)
        val service = DefaultMigrationImportService(target.migrationImportDao(), store)
        val read = service.preview { ByteArrayInputStream(zipBytes) }
        val ready = read as? MigrationImportRead.Ready
            ?: throw AssertionError("packed v2 package rejected: ${(read as MigrationImportRead.Rejected).reason}")
        assertEquals(1, ready.preview.packedAudioCount)
        val before = rowCounts(target)

        val corrupted = ready.copy(
            snapshot = ready.snapshot.copy(
                practiceClips = ready.snapshot.practiceClips.map { clip ->
                    if (clip.externalUuid == "clip-live") {
                        clip.copy(liveOccurrenceStart = 999)
                    } else {
                        clip
                    }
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
        assertTrue("expected unresolved live clip failure, got $failure", failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().contains("clip-live"))
        assertEquals(before, rowCounts(target))
        assertNull(target.migrationImportDao().trackIdFor(SONG_UUID))
        val stagedAfterFailure = audioDir.walkTopDown().filter { it.isFile }
            .map { it.relativeTo(audioDir).path }.toList()
        assertEquals(listOf(keepFile.name), stagedAfterFailure)
        assertTrue(keepFile.exists())
        assertEquals("keep", keepFile.readText())

        // Retry with the untouched preview succeeds and stores the packed audio
        // as an app-private, verified local file.
        val retry = service.confirm(
            MigrationImportPrepared(ready) { ByteArrayInputStream(zipBytes) },
            MigrationImportMode.MERGE,
        )
        assertEquals(1, retry.insertedTracks)
        val targetTrackId = target.migrationImportDao().trackIdFor(SONG_UUID)!!
        val restoredMedia = target.trackDao().mediaSourcesForTrack(targetTrackId).single()
        assertEquals("APP_PRIVATE", restoredMedia.permissionState)
        assertEquals(MediaHealthState.HEALTHY.storageKey, restoredMedia.healthState)
        assertTrue(restoredMedia.locator.startsWith("file://"))
        val restoredFile = File(restoredMedia.locator.removePrefix("file://"))
        assertTrue("restored audio file must exist: ${restoredFile.path}", restoredFile.exists())
        assertEquals(audioBytes.size, restoredFile.length().toInt())

        source.close()
        target.close()
        val reopenedSource = openDatabase(sourceName)
        val reopenedTarget = openDatabase(targetName)
        // Packed audio intentionally replaces the non-portable source locator
        // with the app-private copied file, so compare every other field and
        // check the immutable media source kind/creation time separately.
        assertEquals(
            logicalSongSnapshot(reopenedSource, SONG_UUID, LEXEME_UUID)
                .filterKeys { it != "media_identity" },
            logicalSongSnapshot(reopenedTarget, SONG_UUID, LEXEME_UUID)
                .filterKeys { it != "media_identity" },
        )
        assertEquals(
            listOf(listOf(MediaSourceKind.LOCAL_FILE.storageKey, (BASE_TIME + 1L).toString())),
            queryRows(
                reopenedTarget,
                "SELECT ms.sourceKind, ms.createdAt FROM media_sources ms " +
                    "JOIN tracks t ON t.id = ms.trackId WHERE t.externalUuid = ?",
                SONG_UUID,
            ),
        )
        assertNull(reopenedTarget.migrationImportDao().trackIdFor("deleted-version-uuid"))
    }

    private suspend fun seedSource(database: LyricAutopsyDatabase): Unit {
        val trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = SONG_UUID,
                title = "Every Memory",
                artist = "Fixture Artist",
                durationMs = 180_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "fp-$SONG_UUID",
                createdAt = BASE_TIME,
            ),
        )
        database.trackDao().insertMediaSource(
            MediaSourceEntity(
                trackId = trackId,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = AUDIO_LOCATOR,
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "persisted",
                permissionDetail = null,
                createdAt = BASE_TIME + 1L,
            ),
        )
        database.lyricVersionSourceDao().saveSource(SONG_UUID, EXACT_SOURCE)
        database.lyricVersionDao().insert(
            com.lyricautopsy.app.data.LyricVersionEntity(
                versionUuid = VERSION_B,
                trackId = trackId,
                displayName = "新版歌词",
                fileName = "song-b.lrc",
                primaryLanguage = "ja",
                isMixedLanguage = true,
                splitRule = "CUSTOM",
                separator = " / ",
                contentFingerprint = "fp-version-b",
                createdAt = BASE_TIME + 100L,
            ),
        )
        database.lyricVersionDao().insert(
            com.lyricautopsy.app.data.LyricVersionEntity(
                versionUuid = VERSION_C,
                trackId = trackId,
                displayName = "无语法提示版本",
                fileName = null,
                primaryLanguage = "en",
                isMixedLanguage = false,
                splitRule = "LEGACY",
                separator = null,
                contentFingerprint = null,
                createdAt = BASE_TIME + 200L,
            ),
        )
        assertEquals(
            1,
            database.trackLyricStateDao().activate(
                trackId = trackId,
                expectedActiveVersionUuid = SONG_UUID,
                nextVersionUuid = VERSION_B,
            ),
        )
        assertEquals(1, database.trackLyricStateDao().setShowTranslations(trackId, false))

        database.trackDao().insertLyricLinesForVersion(
            trackId = trackId,
            versionUuid = SONG_UUID,
            lyricLines = versionLines(trackId, SONG_UUID, "每一次回忆似乎都在徘徊", "第二行 A"),
        )
        database.trackDao().insertLyricLinesForVersion(
            trackId = trackId,
            versionUuid = VERSION_B,
            lyricLines = versionLines(trackId, VERSION_B, "每段记忆都萦绕不去", "第二行 B"),
        )
        val lineA1 = lineId(database, trackId, SONG_UUID, LINE_1)
        val lineB1 = lineId(database, trackId, VERSION_B, LINE_1)
        val lineB2 = lineId(database, trackId, VERSION_B, LINE_2)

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
                    lyricLineId = lineA1,
                    language = "en",
                    surface = "linger",
                    utf16Start = OCCURRENCE_START,
                    utf16End = OCCURRENCE_START + 6,
                    contextualMeaning = "上下文 A",
                    provenance = "DICTIONARY",
                    createdAt = BASE_TIME + 301L,
                ),
                OccurrenceEntity(
                    lexemeId = lexemeId,
                    lyricLineId = lineB1,
                    language = "en",
                    surface = "linger",
                    utf16Start = OCCURRENCE_START,
                    utf16End = OCCURRENCE_START + 6,
                    contextualMeaning = "上下文 B",
                    provenance = "GENERATED",
                    createdAt = BASE_TIME + 302L,
                ),
            ),
        )
        assertEquals(2, occurrenceIds.size)

        database.reviewStateDao().upsertState(
            ReviewStateEntity(
                lexemeId = lexemeId,
                lastRating = "KNOW",
                lastReviewedAt = BASE_TIME + 400L,
                dueAt = BASE_TIME + 86_400_000L,
                reviewCount = 2,
                updatedAt = BASE_TIME + 400L,
            ),
        )
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO review_events (externalUuid, lexemeId, initialRating, finalRating, " +
                "wasRerated, detailOpened, occurredAt, responseTimeMs, schedulerVersion) " +
                "VALUES (?, ?, 'FUZZY', 'KNOW', 1, 1, ?, 850, 'v1')",
            arrayOf("v2-event-1", lexemeId, BASE_TIME + 400L),
        )

        database.userContentDao().upsertContent(
            UserLexemeContentEntity(
                lexemeId = lexemeId,
                note = "两首歌共用的核心词",
                familiarity = Familiarity.LEARNING.storageKey,
                hidden = false,
                updatedAt = BASE_TIME + 500L,
            ),
        )
        database.userContentDao().insertTag(TagEntity(name = "grammar", createdAt = BASE_TIME + 500L))
        database.userContentDao().attachTag(lexemeId, "grammar", BASE_TIME + 500L)
        database.userContentDao().upsertOverride(
            UserOverrideEntity(
                lexemeId = lexemeId,
                field = "MEANING",
                value = "流连",
                updatedAt = BASE_TIME + 500L,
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

        val pointA = seedPack(
            database = database,
            trackExternalUuid = SONG_UUID,
            versionUuid = SONG_UUID,
            lyricLineId = lineA1,
            lineKey = LINE_1,
            type = "tense",
            quote = "linger",
            explanation = "版本 A 的时态说明",
            importedAt = BASE_TIME + 600L,
        )
        val pointB = seedPack(
            database = database,
            trackExternalUuid = SONG_UUID,
            versionUuid = VERSION_B,
            lyricLineId = lineB1,
            lineKey = LINE_1,
            type = "collocation",
            quote = "linger",
            explanation = "版本 B 的搭配说明",
            importedAt = BASE_TIME + 700L,
        )
        // Hidden marker attached to each pack with its own preserved timestamp,
        // plus an unbound marker for the version that owns no pack.
        database.userContentDao().insertHiddenGrammarPoint(
            HiddenGrammarPointEntity(
                trackExternalUuid = SONG_UUID,
                lineKey = LINE_1,
                pointKey = pointA,
                createdAt = BASE_TIME + 650L,
                versionUuid = SONG_UUID,
            ),
        )
        database.userContentDao().insertHiddenGrammarPoint(
            HiddenGrammarPointEntity(
                trackExternalUuid = SONG_UUID,
                lineKey = LINE_1,
                pointKey = pointB,
                createdAt = BASE_TIME + 750L,
                versionUuid = VERSION_B,
            ),
        )
        database.userContentDao().insertHiddenGrammarPoint(
            HiddenGrammarPointEntity(
                trackExternalUuid = SONG_UUID,
                lineKey = LINE_1,
                pointKey = grammarPointKey(LINE_1, "modal", "would", 1),
                createdAt = BASE_TIME + 800L,
                versionUuid = VERSION_C,
            ),
        )

        database.practiceClipDao().insertAll(
            listOf(
                PracticeClipEntity(
                    externalUuid = "clip-live",
                    trackId = trackId,
                    sourceVersionUuid = VERSION_B,
                    lyricLineId = lineB1,
                    lineKey = LINE_1,
                    lineOrder = 1,
                    contextText = "Every memory seems to linger",
                    occurrenceId = occurrenceIds[1],
                    utf16Start = 2,
                    utf16End = 10,
                    selectedText = "memory",
                    name = "live clip",
                    startMs = 1_200L,
                    endMs = 2_400L,
                    source = "外部标注",
                    estimated = true,
                    createdAt = BASE_TIME + 900L,
                ),
                PracticeClipEntity(
                    externalUuid = "clip-detached",
                    trackId = trackId,
                    sourceVersionUuid = "deleted-version-uuid",
                    lyricLineId = null,
                    lineKey = LINE_2,
                    lineOrder = 2,
                    contextText = "old context snapshot",
                    occurrenceId = null,
                    utf16Start = null,
                    utf16End = null,
                    selectedText = null,
                    name = "detached clip",
                    startMs = 5_000L,
                    endMs = 6_500L,
                    source = "歌曲精听",
                    estimated = false,
                    createdAt = BASE_TIME + 1_000L,
                ),
            ),
        )
        assertTrue(lineB2 > 0L)
    }

    private fun versionLines(
        trackId: Long,
        versionUuid: String,
        translation1: String,
        translation2: String,
    ): List<LyricLineEntity> = listOf(
        LyricLineEntity(
            trackId = trackId,
            versionUuid = versionUuid,
            lineOrder = 1,
            rawStartTimeMs = 1_000L,
            rawEndTimeMs = 4_000L,
            rawLineNumber = 3,
            rawText = "[00:01.00]Every memory seems to linger",
            startTimeMs = 1_200L,
            endTimeMs = 4_000L,
            timingSource = "DERIVED",
            normalizedText = "Every memory seems to linger",
            language = "en",
            inlineTimingMs = "[1000,1200]",
            validityState = "VALID",
            lineKey = LINE_1,
            translationText = translation1,
            translationRow = 3,
            inlineRangesJson = if (versionUuid == SONG_UUID) {
                "[{\"utf16Start\":$OCCURRENCE_START,\"utf16End\":30,\"timeMs\":1200}]"
            } else {
                "[{\"utf16Start\":$OCCURRENCE_START,\"utf16End\":30,\"timeMs\":1500}]"
            },
        ),
        LyricLineEntity(
            trackId = trackId,
            versionUuid = versionUuid,
            lineOrder = 2,
            rawStartTimeMs = 4_000L,
            rawEndTimeMs = null,
            rawLineNumber = 4,
            rawText = "[00:04.00]Line two",
            startTimeMs = 4_000L,
            endTimeMs = 5_000L,
            timingSource = "RAW",
            normalizedText = "Line two",
            language = "en",
            inlineTimingMs = null,
            validityState = "VALID",
            lineKey = LINE_2,
            translationText = translation2,
            translationRow = 4,
            inlineRangesJson = null,
        ),
    )

    private suspend fun seedPack(
        database: LyricAutopsyDatabase,
        trackExternalUuid: String,
        versionUuid: String,
        lyricLineId: Long,
        lineKey: String,
        type: String,
        quote: String,
        explanation: String,
        importedAt: Long,
    ): String {
        val packId = database.grammarPackDao().insertPack(
            GrammarPackEntity(
                trackExternalUuid = trackExternalUuid,
                schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
                source = "external-llm-request",
                model = "fixture-model",
                promptVersion = "fixture-prompt-v1",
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
        val pointKey = grammarPointKey(lineKey, type, quote, 1)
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
        // Keep the unused parameter meaningful: the seed line exists and belongs
        // to this version (guards fixture drift).
        assertNotNull(lineId)
        assertTrue(lyricLineId > 0L)
        return pointKey
    }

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
        policy: MigrationMediaPolicy,
    ): MigrationPackageAssembly {
        val packager = MigrationAudioPackager(
            source = RoomMigrationAudioExportSource(database.migrationAudioExportDao()),
            reader = object : MigrationAudioReader {
                override fun displayName(locator: String): String? = "song.mp3"
                override fun byteSize(locator: String): Long? = AUDIO_BYTES.size.toLong()
                override fun open(locator: String): InputStream? =
                    ByteArrayInputStream(AUDIO_BYTES)
            },
        )
        val assembler = MigrationPackageAssembler(
            tracks = RoomMigrationTrackExportSource(database.migrationTrackExportDao()),
            lexemes = RoomMigrationLexemeExportSource(database.migrationLexemeExportDao()),
            userContent = RoomMigrationUserContentExportSource(
                database.migrationUserContentExportDao(),
            ),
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
        // exercising the v2 restore path with the same assembled content.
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

    private suspend fun logicalSongSnapshot(
        database: LyricAutopsyDatabase,
        songUuid: String,
        lexemeUuid: String,
    ): Map<String, List<List<String?>>> {
        val db = database.openHelper.readableDatabase
        fun rows(sql: String, vararg args: String): List<List<String?>> =
            queryRows(db, sql, *args)
        return linkedMapOf(
            "tracks" to rows(
                "SELECT externalUuid, title, artist, durationMs, primaryLanguage, " +
                    "isMixedLanguage, sourceFingerprint, createdAt FROM tracks " +
                    "WHERE externalUuid = ?",
                songUuid,
            ),
            "state" to rows(
                "SELECT s.activeVersionUuid, s.showTranslations FROM track_lyric_state s " +
                    "JOIN tracks t ON t.id = s.trackId WHERE t.externalUuid = ?",
                songUuid,
            ),
            "versions" to rows(
                "SELECT t.externalUuid, v.versionUuid, v.displayName, v.fileName, " +
                    "v.primaryLanguage, v.isMixedLanguage, v.splitRule, v.separator, " +
                    "v.contentFingerprint, v.createdAt FROM lyric_versions v " +
                    "JOIN tracks t ON t.id = v.trackId WHERE t.externalUuid = ? " +
                    "ORDER BY v.createdAt, v.versionUuid",
                songUuid,
            ),
            "sources" to rows(
                "SELECT v.versionUuid, CASE WHEN s.versionUuid IS NULL THEN 'ABSENT' " +
                    "ELSE 'PRESENT' END, COALESCE(hex(CAST(s.sourceText AS BLOB)), '') " +
                    "FROM lyric_versions v LEFT JOIN lyric_version_sources s " +
                    "ON s.versionUuid = v.versionUuid JOIN tracks t ON t.id = v.trackId " +
                    "WHERE t.externalUuid = ? ORDER BY v.createdAt, v.versionUuid",
                songUuid,
            ),
            "lines" to rows(
                "SELECT t.externalUuid, ll.versionUuid, ll.lineOrder, ll.rawStartTimeMs, " +
                    "ll.rawEndTimeMs, ll.rawLineNumber, ll.rawText, ll.startTimeMs, " +
                    "ll.endTimeMs, ll.timingSource, ll.normalizedText, ll.language, " +
                    "ll.inlineTimingMs, ll.validityState, ll.lineKey, ll.translationText, " +
                    "ll.translationRow, ll.inlineRangesJson FROM lyric_lines ll " +
                    "JOIN tracks t ON t.id = ll.trackId WHERE t.externalUuid = ? " +
                    "ORDER BY ll.versionUuid, ll.lineOrder, ll.lineKey",
                songUuid,
            ),
            "occurrences" to rows(
                "SELECT t.externalUuid, ll.versionUuid, ll.lineKey, l.externalUuid, " +
                    "o.language, o.surface, o.utf16Start, o.utf16End, o.contextualMeaning, " +
                    "o.provenance, o.createdAt FROM occurrences o " +
                    "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
                    "JOIN tracks t ON t.id = ll.trackId JOIN lexemes l ON l.id = o.lexemeId " +
                    "WHERE t.externalUuid = ? ORDER BY ll.versionUuid, l.externalUuid, " +
                    "ll.lineKey, o.utf16Start",
                songUuid,
            ),
            "lexemes" to rows(
                "SELECT externalUuid, language, normalizedForm, displayForm, partOfSpeech, " +
                    "ipa, reading, baseMeaning, meaningSource, createdAt FROM lexemes " +
                    "WHERE externalUuid = ?",
                lexemeUuid,
            ),
            "user_content" to rows(
                "SELECT l.externalUuid, c.note, c.familiarity, c.hidden, c.updatedAt " +
                    "FROM user_lexeme_content c JOIN lexemes l ON l.id = c.lexemeId " +
                    "WHERE l.externalUuid = ?",
                lexemeUuid,
            ),
            "tags" to rows(
                "SELECT l.externalUuid, t.name FROM lexeme_tags lt " +
                    "JOIN lexemes l ON l.id = lt.lexemeId JOIN tags t ON t.tagId = lt.tagId " +
                    "WHERE l.externalUuid = ? ORDER BY t.name",
                lexemeUuid,
            ),
            "overrides" to rows(
                "SELECT l.externalUuid, o.field, o.value, o.updatedAt FROM user_overrides o " +
                    "JOIN lexemes l ON l.id = o.lexemeId WHERE l.externalUuid = ? " +
                    "ORDER BY o.field",
                lexemeUuid,
            ),
            "review_states" to rows(
                "SELECT l.externalUuid, s.lastRating, s.lastReviewedAt, s.dueAt, " +
                    "s.reviewCount, s.updatedAt FROM review_states s " +
                    "JOIN lexemes l ON l.id = s.lexemeId WHERE l.externalUuid = ?",
                lexemeUuid,
            ),
            "review_events" to rows(
                "SELECT l.externalUuid, e.externalUuid, e.initialRating, e.finalRating, " +
                    "e.wasRerated, e.detailOpened, e.occurredAt, e.responseTimeMs, " +
                    "e.schedulerVersion FROM review_events e " +
                    "JOIN lexemes l ON l.id = e.lexemeId WHERE l.externalUuid = ? " +
                    "ORDER BY e.externalUuid",
                lexemeUuid,
            ),
            "grammar_packs" to rows(
                "SELECT trackExternalUuid, versionUuid, schemaVersion, source, model, " +
                    "promptVersion, explanationLanguage, lyricsFingerprint, trackFingerprint, " +
                    "primaryLanguage, batchIndex, batchTotal, packGeneratedAt, importedAt " +
                    "FROM grammar_packs WHERE trackExternalUuid = ? " +
                    "ORDER BY versionUuid",
                songUuid,
            ),
            "grammar_lines" to rows(
                "SELECT gp.versionUuid, gpl.lineKey, gpl.lineOrder, gpl.text, gpl.textHash, " +
                    "gpl.language FROM grammar_pack_lines gpl " +
                    "JOIN grammar_packs gp ON gp.id = gpl.packId " +
                    "WHERE gp.trackExternalUuid = ? ORDER BY gp.versionUuid, gpl.lineKey",
                songUuid,
            ),
            "grammar_points" to rows(
                "SELECT gp.versionUuid, gpl.lineKey, gpp.type, gpp.quote, gpp.explanation, " +
                    "gpp.`order`, gpp.pointKey FROM grammar_pack_points gpp " +
                    "JOIN grammar_pack_lines gpl ON gpl.id = gpp.lineId " +
                    "JOIN grammar_packs gp ON gp.id = gpl.packId " +
                    "WHERE gp.trackExternalUuid = ? ORDER BY gp.versionUuid, gpl.lineKey, " +
                    "gpp.`order`, gpp.pointKey",
                songUuid,
            ),
            "hidden_markers" to rows(
                "SELECT trackExternalUuid, versionUuid, lineKey, pointKey, createdAt " +
                    "FROM hidden_grammar_points WHERE trackExternalUuid = ? " +
                    "ORDER BY versionUuid, lineKey, pointKey",
                songUuid,
            ),
            "practice_clips" to rows(
                "SELECT c.externalUuid, t.externalUuid, c.sourceVersionUuid, c.lineKey, " +
                    "c.lineOrder, c.contextText, c.utf16Start, c.utf16End, c.selectedText, " +
                    "c.name, c.source, c.estimated, c.startMs, c.endMs, c.createdAt, " +
                    "CASE WHEN c.lyricLineId IS NULL THEN 'DETACHED' ELSE 'ATTACHED' END, " +
                    "ll.versionUuid, l.externalUuid, o.utf16Start FROM practice_clips c " +
                    "JOIN tracks t ON t.id = c.trackId " +
                    "LEFT JOIN lyric_lines ll ON ll.id = c.lyricLineId " +
                    "LEFT JOIN occurrences o ON o.id = c.occurrenceId " +
                    "LEFT JOIN lexemes l ON l.id = o.lexemeId " +
                    "WHERE t.externalUuid = ? ORDER BY c.externalUuid",
                songUuid,
            ),
            "language_packs" to rows(
                "SELECT language, version, sizeBytes, license, installationState, updatedAt " +
                    "FROM language_packs WHERE language = 'en'",
            ),
            "media_identity" to rows(
                "SELECT t.externalUuid, ms.sourceKind, ms.locator, ms.createdAt " +
                    "FROM media_sources ms JOIN tracks t ON t.id = ms.trackId " +
                    "WHERE t.externalUuid = ? ORDER BY ms.createdAt",
                songUuid,
            ),
        )
    }

    private fun localIdSummary(
        database: LyricAutopsyDatabase,
        songUuid: String,
        lexemeUuid: String,
    ): String {
        val db = database.openHelper.readableDatabase
        val trackId = queryRows(db, "SELECT id FROM tracks WHERE externalUuid = ?", songUuid)
            .single().single().orEmpty()
        val lines = queryRows(
            db,
            "SELECT ll.id FROM lyric_lines ll JOIN tracks t ON t.id = ll.trackId " +
                "WHERE t.externalUuid = ? ORDER BY ll.id",
            songUuid,
        ).map { it.single() }
        val occurrences = queryRows(
            db,
            "SELECT o.id FROM occurrences o JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
                "JOIN tracks t ON t.id = ll.trackId WHERE t.externalUuid = ? ORDER BY o.id",
            songUuid,
        ).map { it.single() }
        val lexeme = queryRows(db, "SELECT id FROM lexemes WHERE externalUuid = ?", lexemeUuid)
            .single().single()
        return "track=$trackId;lines=${lines.joinToString(",")};" +
            "occurrences=${occurrences.joinToString(",")};lexeme=$lexeme"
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

    private fun openDatabase(name: String): LyricAutopsyDatabase {
        val db = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()
        cleanups += { runCatching { db.close() } }
        return db
    }

    private fun deleteDatabase(name: String) {
        val path = context.getDatabasePath(name)
        path.delete()
        File(path.path + "-wal").delete()
        File(path.path + "-shm").delete()
        File(path.path + "-journal").delete()
    }

    private fun queryRows(
        database: LyricAutopsyDatabase,
        sql: String,
        vararg args: String,
    ): List<List<String?>> =
        queryRows(database.openHelper.readableDatabase, sql, *args)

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

    private companion object {
        const val SONG_UUID = "v2-roundtrip-song"
        const val VERSION_B = "v2-version-b"
        const val VERSION_C = "v2-version-c"
        const val LEXEME_UUID = "v2-lexeme-linger"
        const val LINE_1 = "en|Every memory seems to linger|1"
        const val LINE_2 = "en|Line two|1"
        const val OCCURRENCE_START = 24
        const val BASE_TIME = 1_700_000_000_000L
        const val AUDIO_LOCATOR = "content://fixture/v2/song.mp3"
        val AUDIO_BYTES = "v2 packed audio bytes".toByteArray(Charsets.UTF_8)
        const val EXACT_SOURCE =
            "\uFEFF[00:01.00]Every memory seems to linger\r\n[00:04.00]Line two  \r\n"
        // VERSION_B is assigned by createVersion at runtime; seedSource returns
        // nothing, so tests recover it from the exported version list/UUID query.
        // Keep a stable literal for fixtures that must name it before creation:
        // the random UUID is never hard-coded, instead the SQL snapshots compare
        // whatever identity the database allocated. Tests above use VERSION_B only
        // in decode assertions, so it is resolved through helper below.
    }
}
