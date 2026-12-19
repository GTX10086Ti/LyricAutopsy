package com.lyricautopsy.app.migration

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.grammarPointKey
import com.lyricautopsy.app.grammar.GRAMMAR_PACK_SCHEMA_VERSION
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream

/** T17 end-to-end on device: T16 bytes → verified preview → explicit confirm → local library. */
@RunWith(AndroidJUnit4::class)
class MigrationImportDeviceContractTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var service: MigrationImportService

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        service = DefaultMigrationImportService(
            database.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun previewIsReadOnlyAndConfirmPreservesIdentityAndRelinkState() = runBlocking {
        val bytes = packageBytes()
        val before = rowCounts()

        val read = service.preview { ByteArrayInputStream(bytes) }
        val ready = read as? MigrationImportRead.Ready
            ?: throw AssertionError("preview failed: ${(read as MigrationImportRead.Rejected).reason}")
        assertTrue(ready.preview.relinkCount >= 1)
        assertEquals(before, rowCounts())

        val prepared = MigrationImportPrepared(ready) { ByteArrayInputStream(bytes) }
        val result = service.confirm(prepared, MigrationImportMode.MERGE)
        assertEquals(2, result.insertedTracks)

        val library = database.trackDao().observeLibrary().first()
        assertEquals(2, library.size)
        assertEquals(
            setOf(TRACK_A, TRACK_B),
            library.map { it.externalUuid }.toSet(),
        )
        assertEquals(
            mapOf(TRACK_A to "fp-$TRACK_A", TRACK_B to "fp-$TRACK_B"),
            library.associate { it.externalUuid to it.sourceFingerprint },
        )
        val imported = database.trackDao().mediaSourcesForTrack(library.first { it.externalUuid == TRACK_A }.trackId).single()
        assertEquals(MediaHealthState.STALE_PERMISSION.storageKey, imported.healthState)
        assertEquals("RELINK_REQUIRED", imported.permissionState)

        // A retry uses the same verified snapshot and cannot duplicate rows.
        service.confirm(prepared, MigrationImportMode.MERGE)
        assertEquals(2, database.trackDao().observeLibrary().first().size)
        assertEquals(2, rowCounts().getValue("lyric_lines"))
    }

    private fun rowCounts(): Map<String, Long> {
        val db = database.openHelper.readableDatabase
        return listOf("tracks", "media_sources", "lyric_lines", "lexemes", "occurrences",
            "review_states", "review_events", "grammar_packs", "user_lexeme_content")
            .associateWith { table ->
                db.query("SELECT COUNT(*) FROM $table", arrayOf<String>()).use { cursor ->
                    cursor.moveToFirst()
                    cursor.getLong(0)
                }
            }
    }

    private fun packageBytes(): ByteArray {
        val audioLocator = MigrationTrackExport.exportedLocator("content://fixture/audio/a")
        val tracks = listOf(
            ExportedTrack(
                externalUuid = TRACK_A, title = "Every memory lingers", artist = "Artist",
                durationMs = 120_000L, primaryLanguage = "en", isMixedLanguage = false,
                sourceFingerprint = "fp-$TRACK_A", createdAt = 1L,
                activeVersionUuid = TRACK_A, showTranslations = true,
                mediaSources = listOf(
                    ExportedMediaSource(
                        sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                        locator = audioLocator, healthState = MediaHealthState.HEALTHY.storageKey,
                        permissionState = "persisted", permissionDetail = null, createdAt = 1L,
                    ),
                ),
            ),
            ExportedTrack(
                externalUuid = TRACK_B, title = "Linger Again", artist = "Artist",
                durationMs = 120_000L, primaryLanguage = "en", isMixedLanguage = false,
                sourceFingerprint = "fp-$TRACK_B", createdAt = 1L, mediaSources = emptyList(),
                activeVersionUuid = TRACK_B, showTranslations = true,
            ),
        )
        val versions = listOf(TRACK_A, TRACK_B).map { uuid ->
            ExportedLyricVersion(
                trackUuid = uuid, versionUuid = uuid, displayName = "原有歌词",
                fileName = null, primaryLanguage = "en", isMixedLanguage = false,
                splitRule = "LEGACY", separator = null, contentFingerprint = null,
                createdAt = 1L, sourceText = null,
            )
        }
        val lines = listOf(
            audioLine(TRACK_A, LINE_A, "Every memory seems to linger"),
            audioLine(TRACK_B, LINE_B, "Linger again"),
        )
        val lexeme = ExportedLexeme(
            externalUuid = LEXEME, language = "en", normalizedForm = "linger",
            displayForm = "linger", partOfSpeech = "verb", ipa = "/ˈlɪŋɡər/", reading = null,
            baseMeaning = "停留", meaningSource = "DICTIONARY", createdAt = 1L,
        )
        val occurrence = ExportedOccurrence(
            lexemeUuid = LEXEME, trackUuid = TRACK_A, lineKey = LINE_A, language = "en",
            versionUuid = TRACK_A,
            surface = "linger", utf16Start = 24, utf16End = 30,
            contextualMeaning = null, provenance = null, createdAt = 1L,
        )
        val point = ExportedGrammarPoint(
            type = "tense", quote = "linger", explanation = "说明", order = 1,
            pointKey = grammarPointKey(LINE_A, "tense", "linger", 1),
        )
        val sections = linkedMapOf<String, String>()
        sections[MigrationSections.TRACKS] = MigrationTrackExport.encodeTracks(tracks)
        sections[MigrationSections.LYRIC_VERSIONS] =
            MigrationTrackExport.encodeLyricVersions(versions)
        sections[MigrationSections.LYRIC_LINES] = MigrationTrackExport.encodeLyricLines(lines)
        sections[MigrationSections.LEXEMES] = MigrationLexemeExport.encodeLexemes(listOf(lexeme))
        sections[MigrationSections.OCCURRENCES] = MigrationLexemeExport.encodeOccurrences(listOf(occurrence))
        sections[MigrationSections.LANGUAGE_PACKS] = MigrationLexemeExport.encodeLanguagePacks(emptyList())
        sections[MigrationSections.REVIEW_STATES] = MigrationReviewExport.encodeReviewStates(
            listOf(ExportedReviewState(LEXEME, "KNOW", 2L, 3L, 1, 2L)),
        )
        sections[MigrationSections.REVIEW_EVENTS] = MigrationReviewExport.encodeReviewEvents(
            listOf(ExportedReviewEvent(LEXEME, "event-1", "FUZZY", "KNOW", true, true, 2L, 100L, "v1")),
        )
        sections[MigrationSections.GRAMMAR_PACKS] = MigrationGrammarExport.encodeGrammarPacks(
            listOf(
                ExportedGrammarPack(
                    metadata = ExportedGrammarPackMetadata(
                        trackExternalUuid = TRACK_A, versionUuid = TRACK_A,
                        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
                        source = "external-llm-request", model = null, promptVersion = null,
                        explanationLanguage = "zh", lyricsFingerprint = "lyrics-a",
                        trackFingerprint = "fp-$TRACK_A", primaryLanguage = "en",
                        batchIndex = 1, batchTotal = 1, packGeneratedAt = 1L, importedAt = 2L,
                    ),
                    lines = listOf(
                        ExportedGrammarLine(LINE_A, 1, "Every memory seems to linger", "hash", "en", listOf(point)),
                    ),
                    hiddenPointKeys = emptyList(), stateAtExport = "READY",
                ),
            ),
        )
        sections[MigrationSections.UNBOUND_GRAMMAR_MARKERS] =
            MigrationGrammarExport.encodeUnboundGrammarMarkers(emptyList())
        sections[MigrationSections.PRACTICE_CLIPS] =
            MigrationPracticeClipExport.encodePracticeClips(emptyList())
        sections[MigrationSections.USER_CONTENT] = MigrationUserContentExport.encodeUserContent(
            listOf(ExportedUserContent(LEXEME, "note", Familiarity.LEARNING.storageKey, false,
                emptyList(), emptyList(), 2L)),
        )
        sections[MigrationSections.AUDIO_FILES] = MigrationAudioExport.encodeAudioFiles(
            listOf(
                ExportedAudioFile(
                    trackUuid = TRACK_A, sourceLocator = audioLocator,
                    sourceKind = MediaSourceKind.LOCAL_FILE.storageKey, originalFileName = null,
                    entryName = null, byteSize = 0L, sha256 = null,
                    status = MigrationAudioExport.MISSING, reason = "需要重新关联",
                ),
            ),
        )
        val summary = MigrationDataSummary.fromSections(
            sections,
            MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION,
        ) ?: throw AssertionError("fixture sections are not arrays")
        val packageValue = MigrationPackage(
            MigrationManifest(
                exportedAt = 1L, appVersionName = "device-import", appVersionCode = 1L,
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary, mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
                schemaVersion = MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION,
            ),
            sections,
        )
        return requireNotNull(
            (MigrationManifestCodec.encode(packageValue) as? MigrationPackageEncode.Valid)?.text,
        ).toByteArray(Charsets.UTF_8)
    }

    private fun audioLine(trackUuid: String, lineKey: String, text: String) = ExportedLyricLine(
        trackUuid = trackUuid, lineKey = lineKey, language = "en", lineOrder = 1,
        versionUuid = trackUuid,
        rawText = text, rawStartTimeMs = 0L, rawEndTimeMs = null, rawLineNumber = 1,
        normalizedText = text, startTimeMs = 0L, endTimeMs = 1_000L,
        timingSource = "RAW", validityState = "VALID", inlineTimingMs = null,
    )

    private companion object {
        const val TRACK_A = "track-a"
        const val TRACK_B = "track-b"
        const val LEXEME = "lexeme-a"
        const val LINE_A = "en|Every memory seems to linger|1"
        const val LINE_B = "en|Linger again|1"
    }
}
