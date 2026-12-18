package com.lyricautopsy.app.lyricimport

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.data.LanguagePackRepositoryImpl
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.grammar.buildRequest
import com.lyricautopsy.app.lexicon.LanguagePackRegistry
import com.lyricautopsy.app.lexicon.LexemeExtractionResult
import com.lyricautopsy.app.lexicon.LexemeExtractionService
import com.lyricautopsy.app.library.TrackImportRepositoryImpl
import com.lyricautopsy.app.library.TrackImportResult
import com.lyricautopsy.app.review.ReviewRepositoryImpl
import com.lyricautopsy.app.search.SearchRepositoryImpl
import com.lyricautopsy.app.search.SearchResultKind
import com.lyricautopsy.app.trackbundle.AudioMetadata
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackBundleFingerprint
import com.lyricautopsy.app.trackbundle.TrackLyrics
import com.lyricautopsy.app.trackbundle.TrackMediaLocator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Ticket 06 storage and original-only study-data contract against real Room:
 * persisted custom split translations, translation-only markers, reopen, and
 * language/keys/grammar/extraction/search/review never reading translation.
 */
@RunWith(AndroidJUnit4::class)
class BilingualSplitDeviceTest {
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
        "ticket06-bilingual-${UUID.randomUUID()}.db".also { files += it }

    @Test
    fun translationSideNegativeOffsetKeepsOriginalPlaybackAfterRoomReopen() = runBlocking {
        val dbName = newFileDatabaseName()
        var database = openDatabase(dbName)
        val source = "[offset:-500]\n" +
            "[00:01.00]<+250><00:01.00>Go\t<-2000>走\n" +
            "[00:03.00]Next line\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Fixture.flac",
            lyricsFileName = "negative-translation-offset.lrc",
            splitRule = "TAB",
        ).withLanguageConfirmation("en", false)
        val result = repository(database).persistReviewed(bundleFor(reviewed), reviewed)
        assertTrue(result is TrackImportResult.Saved)
        val trackId = (result as TrackImportResult.Saved).trackId

        suspend fun assertPlaybackInterval(db: LyricAutopsyDatabase) {
            val lines = db.trackDao().observeLyricLines(trackId).first()
            assertEquals(listOf(750L, 2_500L), lines.map { it.startTimeMs })
            assertEquals(2_500L, lines.first().endTimeMs)
            assertEquals("走", lines.first().translationText)
            val timing = com.lyricautopsy.app.library.EnhancedLrcWordTimingSource
                .timingsFor(lines.first()).single()
            assertEquals(750L, timing.startMs)
            assertEquals(2_500L, timing.endMs)
        }

        assertPlaybackInterval(database)
        database.close()
        database = openDatabase(dbName)
        assertPlaybackInterval(database)
    }

    private fun repository(db: LyricAutopsyDatabase): TrackImportRepositoryImpl =
        TrackImportRepositoryImpl(db.trackDao(), FakeEnvironment)

    private fun bundleFor(reviewed: ReviewedLyrics): TrackBundle {
        val uri = "content://fixture/audio/ticket06"
        val rawLines = reviewed.parseResult.lines.map { it.rawLine }
        return TrackBundle(
            draftId = "draft-${reviewed.contentFingerprint}",
            metadata = AudioMetadata("Fixture Song", "Fixture Artist", 60_000L),
            mediaLocator = TrackMediaLocator(uri, AudioUriPermissionState.Persisted),
            lyrics = TrackLyrics(reviewed.lyricsFileName, reviewed.parseResult, rawLines),
            sourceFingerprint = TrackBundleFingerprint.calculate(uri, rawLines),
        )
    }

    @Test
    fun spaceBoundaryPersistsSeparatesTranslationsAndReopens() = runBlocking {
        val dbName = newFileDatabaseName()
        var database = openDatabase(dbName)
        val source = "[ti:晚风]\n" +
            "[00:12.00]Hold me close 抱紧我\n" +
            "[00:17.00]Hello 世界 Goodbye\n" +
            "[00:22.00]かなGo 走\n" +
            "[00:27.00]走 Goかな\n" +
            "[00:32.00]歌う うた\n" +
            "[00:37.00]we go home tonight\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Fixture.flac",
            lyricsFileName = "bilingual.lrc",
            splitRule = "SPACE_BOUNDARY",
        ).withLanguageConfirmation("en", false)
        assertEquals(6, reviewed.rows.size)
        assertEquals(1, reviewed.rows.count { it.translationText != null })
        assertEquals("Hold me close", reviewed.rows[0].normalizedOriginal)
        assertEquals("抱紧我", reviewed.rows[0].translationText)
        assertTrue(reviewed.rows.drop(1).all { it.translationText == null })
        val bundle = bundleFor(reviewed)

        val result = repository(database).persistReviewed(bundle, reviewed)
        assertTrue(result is TrackImportResult.Saved)
        val saved = result as TrackImportResult.Saved
        val trackId = saved.trackId

        suspend fun assertPersisted(db: LyricAutopsyDatabase) {
            val version = db.lyricVersionDao().versionsForTrack(trackId).single()
            assertEquals("SPACE_BOUNDARY", version.splitRule)
            assertNull(version.separator)
            assertEquals(reviewed.contentFingerprint, version.contentFingerprint)
            assertEquals(source, db.lyricVersionSourceDao().readSource(version.versionUuid))

            val lines = db.trackDao().observeLyricLines(trackId).first()
            assertEquals(6, lines.size)
            assertEquals("Hold me close", lines[0].normalizedText)
            assertEquals("抱紧我", lines[0].translationText)
            assertEquals(2, lines[0].translationRow)
            assertEquals("[00:12.00]Hold me close 抱紧我", lines[0].rawText)
            assertEquals("Hello 世界 Goodbye", lines[1].normalizedText)
            assertNull(lines[1].translationText)
            assertNull(lines[1].translationRow)
            assertEquals(listOf("かなGo 走", "走 Goかな", "歌う うた", "we go home tonight"),
                lines.drop(2).map { it.normalizedText })
            assertTrue(lines.drop(1).all { it.translationText == null && it.translationRow == null })
        }

        assertPersisted(database)
        database.close()
        database = openDatabase(dbName)
        assertPersisted(database)

        val extraction = LexemeExtractionService(
            lexemeDao = database.lexemeDao(),
            languagePackRepository = LanguagePackRepositoryImpl(database.languagePackDao()),
            registry = LanguagePackRegistry(),
        ).extractTrack(
            trackId,
            database.trackLyricStateDao().requireActiveVersionUuid(trackId),
            now = 1_700_000_000_000L,
        )
        assertTrue(extraction is LexemeExtractionResult.Extracted)
        assertNull(database.lexemeDao().findLexeme("en", "抱紧我"))
        assertTrue(database.lexemeDao().occurrences().none { it.surface.contains("抱紧我") })
    }

    @Test
    fun sameTimePairingPersistsSixPlayableLinesAndReopensWithTranslations() = runBlocking {
        val dbName = newFileDatabaseName()
        var database = openDatabase(dbName)
        val source = sameTimestampStoryboardSource()
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Fixture.flac",
            lyricsFileName = "同时间戳.lrc",
            splitRule = "SAME_TIME",
        ).withLanguageConfirmation("en", false)
        val bundle = bundleFor(reviewed)

        val result = repository(database).persistReviewed(bundle, reviewed)
        assertTrue(result is TrackImportResult.Saved)
        val trackId = (result as TrackImportResult.Saved).trackId

        suspend fun assertPersisted(db: LyricAutopsyDatabase) {
            val version = db.lyricVersionDao().versionsForTrack(trackId).single()
            assertEquals("SAME_TIME", version.splitRule)
            assertNull(version.separator)

            val lines = db.trackDao().observeLyricLines(trackId).first()
            assertEquals(6, lines.size)
            val holdMe = lines.single { it.normalizedText == "Hold me close" }
            assertEquals("抱紧我", holdMe.translationText)
            assertEquals(5, holdMe.translationRow)
            assertEquals(12_000L, holdMe.startTimeMs)
            assertEquals(17_000L, holdMe.endTimeMs)
            val river = lines.single { it.normalizedText == "We follow the river" }
            assertNull(river.translationText)
            assertNull(river.translationRow)
            // One interval per pair; no translation occupies a playback interval.
            assertEquals(
                listOf(12_000L, 17_000L, 22_000L, 28_000L, 34_000L, 60_000L),
                lines.map { it.endTimeMs },
            )
            assertTrue(lines.none { it.normalizedText in setOf("抱紧我", "雨已离开长街", "让街灯带我们回家") })
            fun highlightAt(positionMs: Long): Int =
                lines.indexOfLast { it.startTimeMs <= positionMs }.coerceAtLeast(0)
            assertEquals(1, highlightAt(12_000L))
            assertEquals("抱紧我", lines[highlightAt(12_000L)].translationText)
            assertEquals(2, highlightAt(17_000L))
            assertEquals("让街灯带我们回家", lines[highlightAt(17_000L)].translationText)
        }

        assertPersisted(database)
        database.close()
        database = openDatabase(dbName)
        assertPersisted(database)
    }

    @Test
    fun equalStartsUnderNonePersistAsDistinctValidLinesWithSharedEndAndReopen() = runBlocking {
        val dbName = newFileDatabaseName()
        var database = openDatabase(dbName)
        val source = "[00:12.00]<00:12.20>First<00:12.60>\n" +
            "[00:12.00]Second\n" +
            "[00:14.00]Third\n" +
            "[00:14.01]Near equal\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Fixture.flac",
            lyricsFileName = "equal.lrc",
        ).withLanguageConfirmation("en", false)
        val result = repository(database).persistReviewed(bundleFor(reviewed), reviewed)
        assertTrue(result is TrackImportResult.Saved)
        val trackId = (result as TrackImportResult.Saved).trackId

        suspend fun assertPersisted(db: LyricAutopsyDatabase) {
            val lines = db.trackDao().observeLyricLines(trackId).first()
            assertEquals(4, lines.size)
            assertEquals(listOf(12_000L, 12_000L, 14_000L, 14_010L), lines.map { it.startTimeMs })
            assertEquals(listOf(14_000L, 14_000L, 14_010L, 60_000L), lines.map { it.endTimeMs })
            assertEquals(listOf("First", "Second", "Third", "Near equal"), lines.map { it.normalizedText })
            assertTrue(lines.all { it.validityState == LyricLineValidityState.VALID.storageKey })
            assertEquals("12200,12600", lines[0].inlineTimingMs)
            assertTrue(lines.all { it.translationText == null && it.translationRow == null })
            // Follow-playback selects the last original whose start <= playhead.
            fun highlightAt(position: Long): Int =
                lines.indexOfLast { it.startTimeMs <= position }.coerceAtLeast(0)
            assertEquals(1, highlightAt(12_000L))
            assertEquals(2, highlightAt(14_000L))
            assertEquals(3, highlightAt(14_010L))
        }

        assertPersisted(database)
        database.close()
        database = openDatabase(dbName)
        assertPersisted(database)
    }

    @Test
    fun noneRulePersistsElevenUntouchedOriginalsAndReopensWithRepeatedChorus() = runBlocking {
        val dbName = newFileDatabaseName()
        var database = openDatabase(dbName)
        val source = "[ti:晚风]\n" +
            "[00:06.00]The rain has left the avenue\n" +
            "[00:06.00]雨已离开长街\n" +
            "[00:12.00]<00:12.20>Hold me close<00:12.60>\n" +
            "[00:12.00]抱紧我\n" +
            "[00:17.00]Let the streetlights lead us home\n" +
            "[00:17.00]让街灯带我们回家\n" +
            "[00:22.00]Hold me close\n" +
            "[00:22.00]每个转弯我都记得\n" +
            "[00:28.00]We follow the river\n" +
            "[00:34.00]Until the morning comes\n" +
            "[00:34.00]直到清晨来临\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Fixture.flac",
            lyricsFileName = "同时间戳.lrc",
        ).withLanguageConfirmation("en", false)
        val result = repository(database).persistReviewed(bundleFor(reviewed), reviewed)
        assertTrue(result is TrackImportResult.Saved)
        val trackId = (result as TrackImportResult.Saved).trackId

        suspend fun assertPersisted(db: LyricAutopsyDatabase) {
            val lines = db.trackDao().observeLyricLines(trackId).first()
            assertEquals(11, lines.size)
            assertTrue(lines.all { it.translationText == null && it.translationRow == null })
            assertTrue(lines.all { it.validityState == LyricLineValidityState.VALID.storageKey })
            assertEquals(11, lines.map { it.lineKey }.distinct().size)
            assertEquals(
                listOf(6_000L, 6_000L, 12_000L, 12_000L, 17_000L, 17_000L, 22_000L, 22_000L, 28_000L, 34_000L, 34_000L),
                lines.map { it.startTimeMs },
            )
            assertEquals(12_000L, lines[0].endTimeMs)
            assertEquals(17_000L, lines[2].endTimeMs)
            // Repeated chorus keeps distinct keys and intervals, never one translation interval.
            val chorus = lines.filter { it.normalizedText == "Hold me close" }
            assertEquals(2, chorus.size)
            assertEquals(listOf("en|Hold me close|1", "en|Hold me close|2"), chorus.map { it.lineKey })
            assertEquals(17_000L, chorus[0].endTimeMs)
            assertEquals(28_000L, chorus[1].endTimeMs)
            assertEquals("12200,12600", lines[2].inlineTimingMs)
        }

        assertPersisted(database)
        database.close()
        database = openDatabase(dbName)
        assertPersisted(database)
    }

    @Test
    fun untimedNextPersistsMultiTimestampOriginalWithOneCompanionAndReopen() = runBlocking {
        val dbName = newFileDatabaseName()
        var database = openDatabase(dbName)
        val source = "[00:04.00][00:05.00]Repeat\n副歌译文\n[00:08.00]Unmatched original\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Fixture.flac",
            lyricsFileName = "相邻译文.lrc",
            splitRule = "UNTIMED_NEXT",
        ).withLanguageConfirmation("en", false)
        val result = repository(database).persistReviewed(bundleFor(reviewed), reviewed)
        assertTrue(result is TrackImportResult.Saved)
        val trackId = (result as TrackImportResult.Saved).trackId

        suspend fun assertPersisted(db: LyricAutopsyDatabase) {
            val lines = db.trackDao().observeLyricLines(trackId).first()
            assertEquals(3, lines.size)
            assertEquals(listOf(4_000L, 5_000L, 8_000L), lines.map { it.startTimeMs })
            assertEquals("副歌译文", lines[0].translationText)
            assertEquals("副歌译文", lines[1].translationText)
            assertEquals(2, lines[0].translationRow)
            assertEquals(2, lines[1].translationRow)
            assertEquals("副歌译文", lines[1].translationText)
            assertNull(lines[2].translationText)
            assertNull(lines[2].translationRow)
            assertEquals("Unmatched original", lines[2].normalizedText)
            // No interval is allocated to the companion: two originals, two intervals.
            assertEquals(listOf(5_000L, 8_000L, 60_000L), lines.map { it.endTimeMs })
            assertTrue(lines.all { it.language == "en" })
        }

        assertPersisted(database)
        database.close()
        database = openDatabase(dbName)
        assertPersisted(database)
    }

    @Test
    fun customSplitPersistsTranslationsSeparatelyAndOnlyOriginalsEnterStudyMaterial() = runBlocking {
        val dbName = newFileDatabaseName()
        var database = openDatabase(dbName)
        val source = "\uFEFF[ti:夜]\r\n" +
            "[00:06.00]Hold me close\r\n" +
            "[00:12.00]<00:12.20>Hold me close<00:12.60> | <00:13.00>Please remember 抱紧我<00:13.50>\r\n" +
            "[00:17.00]Every memory seems to linger\r\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Fixture.flac",
            lyricsFileName = "bilingual.lrc",
            splitRule = "CUSTOM",
            separator = " | ",
        ).withLanguageConfirmation("en", false)
        val bundle = bundleFor(reviewed)

        val result = repository(database).persistReviewed(bundle, reviewed)
        assertTrue(result is TrackImportResult.Saved)
        val saved = result as TrackImportResult.Saved
        val trackId = saved.trackId

        suspend fun assertPersisted(db: LyricAutopsyDatabase) {
            val version = db.lyricVersionDao().versionsForTrack(trackId).single()
            assertEquals("CUSTOM", version.splitRule)
            assertEquals(" | ", version.separator)
            assertEquals(reviewed.contentFingerprint, version.contentFingerprint)
            assertEquals(source, db.lyricVersionSourceDao().readSource(version.versionUuid))

            val lines = db.trackDao().observeLyricLines(trackId).first()
            assertEquals(3, lines.size)
            assertEquals(
                listOf("Hold me close", "Hold me close", "Every memory seems to linger"),
                lines.map { it.normalizedText },
            )
            assertTrue(lines.all { it.language == "en" })
            assertNull(lines[0].translationText)
            assertNull(lines[0].translationRow)
            assertEquals("Please remember 抱紧我", lines[1].translationText)
            assertEquals(3, lines[1].translationRow)
            assertEquals(
                "[00:12.00]<00:12.20>Hold me close<00:12.60> | <00:13.00>Please remember 抱紧我<00:13.50>",
                lines[1].rawText,
            )
            assertEquals("12200,12600", lines[1].inlineTimingMs)
            assertNull(lines[2].translationText)
            assertNull(lines[2].translationRow)
            assertEquals(
                listOf("en|Hold me close|1", "en|Hold me close|2", "en|Every memory seems to linger|1"),
                lines.map { it.lineKey },
            )
            // Ticket 09: only the original-side inline marker becomes a reliable
            // span; translation markers and untagged rows keep null.
            assertEquals(
                "[{\"utf16Start\":0,\"utf16End\":13,\"timeMs\":12200}]",
                lines[1].inlineRangesJson,
            )
            assertNull(lines[0].inlineRangesJson)
            assertNull(lines[2].inlineRangesJson)
            assertFalse(lines.any { it.lineKey.contains("remember") || it.lineKey.contains("抱紧我") })

            // Grammar request/fingerprint read only the normalized originals.
            val request = buildRequest(
                trackExternalUuid = saved.externalUuid,
                versionUuid = lines.first().versionUuid,
                trackTitle = "Fixture Song",
                primaryLanguage = "en",
                trackFingerprint = bundle.sourceFingerprint,
                lines = lines,
                generatedAt = 1_700_000_000_000L,
            )
            val requestLines = request.batches.flatMap { it.lines }
            assertEquals(
                listOf("Hold me close", "Hold me close", "Every memory seems to linger"),
                requestLines.map { it.text },
            )
            assertTrue(requestLines.none { it.text.contains("remember") || it.text.contains("抱紧我") })
        }

        assertPersisted(database)
        database.close()
        database = openDatabase(dbName)
        assertPersisted(database)

        // Lexeme extraction and Occurrence creation use originals only.
        val extraction = LexemeExtractionService(
            lexemeDao = database.lexemeDao(),
            languagePackRepository = LanguagePackRepositoryImpl(database.languagePackDao()),
            registry = LanguagePackRegistry(),
        ).extractTrack(
            trackId,
            database.trackLyricStateDao().requireActiveVersionUuid(trackId),
            now = 1_700_000_000_000L,
        )
        assertTrue(extraction is LexemeExtractionResult.Extracted)
        val lexemes = database.lexemeDao().lexemes()
        val occurrences = database.lexemeDao().occurrences()
        assertTrue(occurrences.isNotEmpty())
        assertNull(database.lexemeDao().findLexeme("en", "remember"))
        assertNull(database.lexemeDao().findLexeme("en", "please"))
        assertTrue(lexemes.none { it.normalizedForm == "remember" || it.normalizedForm == "please" })
        assertTrue(occurrences.none { it.surface.contains("remember", true) || it.surface.contains("抱紧我") })
        assertNotNull(database.lexemeDao().findLexeme("en", "linger"))

        // Search matches normalized originals only; no translation snippets or hits.
        val search = SearchRepositoryImpl(database.searchDao())
        assertTrue(search.search("remember").first().isEmpty())
        assertTrue(search.search("抱紧我").first().isEmpty())
        val lingerHits = search.search("linger").first()
        val lineHit = lingerHits.single { it.kind == SearchResultKind.LYRIC_LINE }
        assertEquals("Every memory seems to linger", lineHit.title)
        assertFalse(lingerHits.any { it.title.contains("Please remember") })

        // Review contexts show the original only and never the translation.
        val linger = database.lexemeDao().findLexeme("en", "linger")!!
        val contexts = ReviewRepositoryImpl(database.lexemeDao())
            .observeLexemeContexts(linger.lexemeId, "en").first()
        assertTrue(contexts.isNotEmpty())
        assertTrue(contexts.all { it.lineText == "Every memory seems to linger" })
        assertTrue(contexts.none { it.lineText.contains("remember") || it.lineText.contains("抱紧我") })
    }

    /**
     * Ticket 09: the exact second "go" after a supplementary character keeps
     * its own UTF-16 span through a real Room save/close/reopen, and the V1.1
     * source derives the same audio boundaries from the reopened row.
     */
    @Test
    fun reliableSpansPersistAcrossReopenAndSelectSecondGoAfterEmoji() = runBlocking {
        val dbName = newFileDatabaseName()
        var database = openDatabase(dbName)
        val source = "[00:12.00]<00:12.00>Hold me close 😀 go <00:12.35>go <00:12.80>home\n" +
            "[00:17.00]Let the streetlights lead us home\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Fixture.flac",
            lyricsFileName = "bilingual.lrc",
        ).withLanguageConfirmation("en", false)
        val result = repository(database).persistReviewed(bundleFor(reviewed), reviewed)
        assertTrue(result is TrackImportResult.Saved)
        val trackId = (result as TrackImportResult.Saved).trackId

        suspend fun assertReopened(db: LyricAutopsyDatabase) {
            val lines = db.trackDao().observeLyricLines(trackId).first()
            assertEquals(2, lines.size)
            assertEquals("Hold me close 😀 go go home", lines[0].normalizedText)
            assertEquals("12000,12350,12800", lines[0].inlineTimingMs)
            assertEquals(
                "[{\"utf16Start\":0,\"utf16End\":19,\"timeMs\":12000}," +
                    "{\"utf16Start\":20,\"utf16End\":22,\"timeMs\":12350}," +
                    "{\"utf16Start\":23,\"utf16End\":27,\"timeMs\":12800}]",
                lines[0].inlineRangesJson,
            )
            assertNull(lines[1].inlineRangesJson)
            val second = com.lyricautopsy.app.library.EnhancedLrcWordTimingSource
                .timingsFor(lines[0]).single { it.utf16Start == 20 && it.utf16End == 22 }
            assertEquals("go", lines[0].normalizedText.substring(second.utf16Start, second.utf16End))
            assertEquals(12_350L, second.startMs)
            assertEquals(12_800L, second.endMs)
        }

        assertReopened(database)
        database.close()
        database = openDatabase(dbName)
        assertReopened(database)
    }

    @Test
    fun splitRepeatedWordMarkerPersistsOnlySecondOccurrenceAfterReopen() = runBlocking {
        val dbName = newFileDatabaseName()
        var database = openDatabase(dbName)
        val source = "[00:01.00]go <00:02.00>go\t<00:03.00>走\n" +
            "[00:04.00]next line\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Fixture.flac",
            lyricsFileName = "repeated-word.lrc",
            splitRule = "CUSTOM",
            separator = "\t",
        ).withLanguageConfirmation("en", false)
        val result = repository(database).persistReviewed(bundleFor(reviewed), reviewed)
        assertTrue(result is TrackImportResult.Saved)
        val trackId = (result as TrackImportResult.Saved).trackId

        suspend fun assertReopened(db: LyricAutopsyDatabase) {
            val lines = db.trackDao().observeLyricLines(trackId).first()
            assertEquals("go go", lines.first().normalizedText)
            assertEquals("走", lines.first().translationText)
            assertEquals(
                "[{\"utf16Start\":3,\"utf16End\":5,\"timeMs\":2000}]",
                lines.first().inlineRangesJson,
            )
            val request = com.lyricautopsy.app.library.EnhancedLrcWordTimingSource.timingsFor(lines.first())
            assertEquals(1, request.size)
            assertEquals(3, request.single().utf16Start)
            assertEquals(5, request.single().utf16End)
            assertEquals(2_000L, request.single().startMs)
            assertEquals(4_000L, request.single().endMs)
        }

        assertReopened(database)
        database.close()
        database = openDatabase(dbName)
        assertReopened(database)
    }

    @Test
    fun originalSideTimingSurvivesUnmarkedTranslationAfterRoomReopen() = runBlocking {
        val dbName = newFileDatabaseName()
        var database = openDatabase(dbName)
        val source = "[00:01.00]<00:01.00>Go\t走\n[00:03.00]Next line\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Fixture.flac",
            lyricsFileName = "unmarked-translation.lrc",
            splitRule = "CUSTOM",
            separator = "\t",
        ).withLanguageConfirmation("en", false)
        val result = repository(database).persistReviewed(bundleFor(reviewed), reviewed)
        assertTrue(result is TrackImportResult.Saved)
        val trackId = (result as TrackImportResult.Saved).trackId

        suspend fun assertTiming(db: LyricAutopsyDatabase) {
            val line = db.trackDao().observeLyricLines(trackId).first().first()
            assertEquals("Go", line.normalizedText)
            assertEquals("走", line.translationText)
            val timing = com.lyricautopsy.app.library.EnhancedLrcWordTimingSource
                .timingsFor(line).single()
            assertEquals(1_000L, timing.startMs)
            assertEquals(3_000L, timing.endMs)
        }
        assertTiming(database)
        database.close()
        database = openDatabase(dbName)
        assertTiming(database)
    }

    /** Ticket 09 with Ticket 08's SAME_TIME pairing: only original markers survive. */
    @Test
    fun pairedRowFixtureKeepsOriginalSpansAndDropsTranslationTiming() = runBlocking {
        val dbName = newFileDatabaseName()
        var database = openDatabase(dbName)
        val source = "[00:12.00]<00:12.00>Hold me close 😀 go <00:12.35>go <00:12.80>home\n" +
            "[00:12.00]<00:13.00>抱紧我 go <00:13.50>\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Fixture.flac",
            lyricsFileName = "paired.lrc",
            splitRule = "SAME_TIME",
        ).withLanguageConfirmation("en", false)
        val result = repository(database).persistReviewed(bundleFor(reviewed), reviewed)
        assertTrue(result is TrackImportResult.Saved)
        val trackId = (result as TrackImportResult.Saved).trackId

        suspend fun assertReopened(db: LyricAutopsyDatabase) {
            val lines = db.trackDao().observeLyricLines(trackId).first()
            assertEquals(1, lines.size)
            assertEquals("Hold me close 😀 go go home", lines[0].normalizedText)
            assertEquals("抱紧我 go", lines[0].translationText)
            assertEquals(2, lines[0].translationRow)
            // The translation row's <00:13.00>/<00:13.50> tags never enter the
            // original's inlineTimingMs or inlineRangesJson.
            assertEquals("12000,12350,12800", lines[0].inlineTimingMs)
            assertEquals(
                "[{\"utf16Start\":0,\"utf16End\":19,\"timeMs\":12000}," +
                    "{\"utf16Start\":20,\"utf16End\":22,\"timeMs\":12350}," +
                    "{\"utf16Start\":23,\"utf16End\":27,\"timeMs\":12800}]",
                lines[0].inlineRangesJson,
            )
        }

        assertReopened(database)
        database.close()
        database = openDatabase(dbName)
        assertReopened(database)
    }

    private fun sameTimestampStoryboardSource(): String {
        val orig = listOf(
            "The rain has left the avenue",
            "Hold me close",
            "Let the streetlights lead us home",
            "I remember every turn",
            "We follow the river",
            "Until the morning comes",
        )
        val cn = listOf(
            "雨已离开长街",
            "抱紧我",
            "让街灯带我们回家",
            "每个转弯我都记得",
            "",
            "直到清晨来临",
        )
        val times = listOf(6, 12, 17, 22, 28, 34)
        return buildString {
            appendLine("[ti:晚风]")
            orig.indices.forEach { index ->
                val stamp = String.format("00:%02d.00", times[index])
                appendLine("[$stamp]${orig[index]}")
                if (cn[index].isNotEmpty()) {
                    appendLine("[$stamp]${cn[index]}")
                }
            }
        }
    }

    private object FakeEnvironment : AudioImportEnvironment {
        override fun resolveDisplayName(uriString: String): String = "Fixture.flac"
        override fun persistReadPermission(uriString: String) = Unit
        override fun hasPersistedReadPermission(uriString: String): Boolean = true
    }
}
