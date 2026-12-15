package com.lyricautopsy.app.lyricimport

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.data.LanguagePackRepositoryImpl
import com.lyricautopsy.app.data.LyricAutopsyDatabase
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
            "[00:17.00]Hello 世界 Goodbye\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Fixture.flac",
            lyricsFileName = "bilingual.lrc",
            splitRule = "SPACE_BOUNDARY",
        ).withLanguageConfirmation("en", false)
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
            assertEquals(2, lines.size)
            assertEquals("Hold me close", lines[0].normalizedText)
            assertEquals("抱紧我", lines[0].translationText)
            assertEquals(2, lines[0].translationRow)
            assertEquals("[00:12.00]Hold me close 抱紧我", lines[0].rawText)
            assertEquals("Hello 世界 Goodbye", lines[1].normalizedText)
            assertNull(lines[1].translationText)
            assertNull(lines[1].translationRow)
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
            assertTrue(lines.all { it.inlineRangesJson == null })
            assertFalse(lines.any { it.lineKey.contains("remember") || it.lineKey.contains("抱紧我") })

            // Grammar request/fingerprint read only the normalized originals.
            val request = buildRequest(
                trackExternalUuid = saved.externalUuid,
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
        ).extractTrack(trackId, now = 1_700_000_000_000L)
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

    private object FakeEnvironment : AudioImportEnvironment {
        override fun resolveDisplayName(uriString: String): String = "Fixture.flac"
        override fun persistReadPermission(uriString: String) = Unit
        override fun hasPersistedReadPermission(uriString: String): Boolean = true
    }
}
