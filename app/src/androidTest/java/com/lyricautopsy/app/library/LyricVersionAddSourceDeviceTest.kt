package com.lyricautopsy.app.library

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_CUSTOM
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_TAB
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.LyricVersionEntity
import com.lyricautopsy.app.data.LyricVersionDao
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.lyricimport.ReviewedLyrics
import com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder
import com.lyricautopsy.app.migration.MigrationAppIdentity
import com.lyricautopsy.app.migration.MigrationAudioPackager
import com.lyricautopsy.app.migration.MigrationAudioReader
import com.lyricautopsy.app.migration.MigrationMediaPolicy
import com.lyricautopsy.app.migration.MigrationPackageAssemblyResult
import com.lyricautopsy.app.migration.MigrationPackageAssembler
import com.lyricautopsy.app.migration.MigrationSections
import com.lyricautopsy.app.migration.MigrationTrackExport
import com.lyricautopsy.app.migration.RoomMigrationAudioExportSource
import com.lyricautopsy.app.migration.RoomMigrationGrammarExportSource
import com.lyricautopsy.app.migration.RoomMigrationLexemeExportSource
import com.lyricautopsy.app.migration.RoomMigrationPracticeClipExportSource
import com.lyricautopsy.app.migration.RoomMigrationReviewExportSource
import com.lyricautopsy.app.migration.RoomMigrationTrackExportSource
import com.lyricautopsy.app.migration.RoomMigrationUserContentExportSource
import java.io.File
import java.io.InputStream
import java.util.UUID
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
 * Ticket 20 · S2.07, S2.12–13, S4.07, S4.09–10, S6.05–06 · Stories 31–32, 35,
 * 38, 52 · Database §§4–7.
 *
 * Real Room v14 over file-backed databases: add-version compares the §4
 * content digest across all versions of the Song including inactive ones,
 * verifies stored source, output and confirmed language before reuse, inserts
 * a fresh version + exact source + owned lines and activates through Ticket
 * 19's guarded operation in one transaction, rejects stale selections with no
 * writes, rolls back after an injected failure following line inserts, reopens
 * and exports both the new version and its predecessor.
 */
@RunWith(AndroidJUnit4::class)
class LyricVersionAddSourceDeviceTest {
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
        "ticket20-add-${UUID.randomUUID()}.db".also { files += it }

    private fun roomSource(
        db: LyricAutopsyDatabase,
        versionDao: LyricVersionDao = db.lyricVersionDao(),
    ) = RoomLyricVersionManagementSource(
        versionDao,
        db.trackLyricStateDao(),
        db,
    )

    private fun reviewed(
        source: String = "[00:01.00]Hello\t你好\n[00:03.00]World\n",
        fileName: String? = "新增歌词.lrc",
        rule: String = LYRIC_SPLIT_RULE_TAB,
        separator: String? = null,
        language: String? = "en",
        mixed: Boolean = false,
    ): ReviewedLyrics = ReviewedLyricsBuilder.build(
        sourceText = source,
        audioFileName = "",
        lyricsFileName = fileName,
        primaryLanguage = language,
        isMixedLanguage = mixed,
        splitRule = rule,
        separator = separator,
    )

    @Test
    fun reparseLoadsExactStoredSourceAndSettingsAfterReopenAndLegacyHasNoSource() = runBlocking {
        val name = newFileDatabaseName()
        var db = openDatabase(name)
        val song = seedSong(db, external = "reparse-source-song")
        // Exceeds the 256 KiB DAO byte chunk, with multi-byte characters
        // crossing chunk boundaries. The saved source must not be truncated.
        val originalSource = "\uFEFF[00:01.00]${"你".repeat(300_000)}\t你好\r\n"
        val added = roomSource(db).addVersion(song, "reparse-source-song", reviewed(
            source = originalSource,
            fileName = "saved.lrc",
            rule = LYRIC_SPLIT_RULE_TAB,
            language = "en",
            mixed = true,
        )) as LyricVersionAddOutcome.Added
        val legacy = roomSource(db).reparseSource(song, "reparse-source-song")
        assertNotNull(legacy)
        assertNull(legacy!!.sourceText)
        assertEquals("LEGACY", legacy.splitRule)
        db.close()
        opened.remove(db)
        db = openDatabase(name)
        val reparse = roomSource(db).reparseSource(song, added.versionUuid)
        assertNotNull(reparse)
        assertEquals(originalSource, reparse!!.sourceText)
        assertEquals("saved.lrc", reparse.fileName)
        assertEquals(LYRIC_SPLIT_RULE_TAB, reparse.splitRule)
        assertEquals("en", reparse.primaryLanguage)
        assertTrue(reparse.isMixedLanguage)
    }

    private fun legacyLine(
        order: Int = 1,
        text: String = "Legacy line",
        startMs: Long = 500L,
    ) = LyricLineEntity(
        trackId = 0L,
        versionUuid = "",
        lineOrder = order,
        rawStartTimeMs = startMs,
        rawEndTimeMs = startMs + 1_000L,
        rawLineNumber = order,
        rawText = "[00:00.50]$text",
        startTimeMs = startMs,
        endTimeMs = startMs + 1_000L,
        timingSource = LyricTimingSource.RAW.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
    )

    private suspend fun seedSong(
        db: LyricAutopsyDatabase,
        external: String,
        title: String = "添词之歌",
        primaryLanguage: String? = "en",
        isMixedLanguage: Boolean = false,
        durationMs: Long = 40_000L,
        withLegacyLines: Boolean = true,
    ): Long {
        val trackId = db.trackDao().insertTrack(
            TrackEntity(
                externalUuid = external,
                title = title,
                artist = "Fixture Artist",
                durationMs = durationMs,
                primaryLanguage = primaryLanguage,
                isMixedLanguage = isMixedLanguage,
                sourceFingerprint = "fingerprint-$external",
                createdAt = 1_700_000_000_000L,
            ),
        )
        if (withLegacyLines) {
            db.trackDao().insertLyricLinesForVersion(
                trackId,
                external,
                listOf(legacyLine()),
            )
        }
        // Recording row in the unavailable state: adding lyrics must never
        // touch it or require audio access.
        db.trackDao().insertMediaSource(
            MediaSourceEntity(
                trackId = trackId,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://fixture/missing-$external.flac",
                healthState = MediaHealthState.ERROR.storageKey,
                permissionState = "ERROR",
                permissionDetail = "录音不可用",
                createdAt = 1_700_000_000_000L,
                recordingRevision = 2,
            ),
        )
        return trackId
    }

    private suspend fun snapshot(
        db: LyricAutopsyDatabase,
        trackId: Long,
        external: String,
        otherTrackId: Long,
        otherExternal: String,
    ): List<Any?> {
        val versions = db.lyricVersionDao().versionsForTrack(trackId)
        return listOf(
            db.trackDao().findByExternalUuid(external),
            db.trackLyricStateDao().stateFor(trackId),
            versions.map { version ->
                version to db.lyricVersionSourceDao().sourceFor(version.versionUuid)
            },
            versions.map { version ->
                db.lexemeDao().lyricLinesForVersion(trackId, version.versionUuid)
            },
            db.trackDao().mediaSourcesForTrack(trackId),
            db.lyricVersionDao().versionsForTrack(otherTrackId),
            db.trackLyricStateDao().stateFor(otherTrackId),
            db.lexemeDao().lyricLinesForVersion(otherTrackId, otherExternal),
            db.trackDao().findByExternalUuid(otherExternal),
        )
    }

    private fun rawCount(db: LyricAutopsyDatabase, sql: String): Int =
        db.openHelper.readableDatabase.query(sql).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    @Test
    fun addsFreshVersionWithExactSourceOwnedLinesGuardedActivationAndKeepsSongAndRecording() =
        runBlocking {
            val dbName = newFileDatabaseName()
            var db = openDatabase(dbName)
            val external = "song-identity-uuid"
            val song = seedSong(
                db,
                external = external,
                primaryLanguage = "en",
                isMixedLanguage = false,
                durationMs = 40_000L,
            )
            val otherExternal = "other-song-uuid"
            val otherSong = seedSong(db, external = otherExternal, title = "另一首")
            assertEquals(
                1,
                db.trackLyricStateDao().setShowTranslations(song, false),
            )
            val trackBefore = db.trackDao().findByExternalUuid(external)!!
            val mediaBefore = db.trackDao().mediaSourcesForTrack(song)
            val legacyLinesBefore = db.lexemeDao().lyricLinesForVersion(song, external)
            val otherBefore = snapshot(db, otherSong, otherExternal, otherSong, otherExternal)

            // BOM + CRLF must survive verbatim; the digest normalizes them only.
            val sourceText = "\uFEFF[ti:夜]\r\n[00:01.00]Hello\t你好\r\n[00:03.00]World\r\n"
            val reviewed = reviewed(
                source = sourceText,
                fileName = "新增歌词.lrc",
                rule = LYRIC_SPLIT_RULE_TAB,
                language = "ja",
                mixed = true,
            )
            val source = roomSource(db)
            val outcome = source.addVersion(song, external, reviewed)
            val added = outcome as LyricVersionAddOutcome.Added
            assertNotEquals(external, added.versionUuid)
            assertEquals("新增歌词.lrc", added.displayName)

            val versions = db.lyricVersionDao().versionsForTrack(song)
            assertEquals(2, versions.size)
            val version = db.lyricVersionDao().versionFor(song, added.versionUuid)!!
            assertEquals("新增歌词.lrc", version.displayName)
            assertEquals("新增歌词.lrc", version.fileName)
            assertEquals("ja", version.primaryLanguage)
            assertTrue(version.isMixedLanguage)
            assertEquals(LYRIC_SPLIT_RULE_TAB, version.splitRule)
            assertNull(version.separator)
            assertEquals(reviewed.contentFingerprint, version.contentFingerprint)
            assertEquals("添词之歌", db.trackDao().findByExternalUuid(external)!!.title)

            // Exact decoded source survives the byte write.
            assertEquals(sourceText, db.lyricVersionSourceDao().sourceFor(added.versionUuid))
            assertEquals(
                sourceText.toByteArray(Charsets.UTF_8).size.toLong(),
                db.lyricVersionSourceDao().sourceByteLength(added.versionUuid),
            )

            // Owned lines: ordered, version-bound, with translations and raw rows.
            val lines = db.lexemeDao().lyricLinesForVersion(song, added.versionUuid)
            assertEquals(reviewed.rows.size, lines.size)
            lines.forEachIndexed { index, line ->
                val row = reviewed.rows[index]
                assertEquals(added.versionUuid, line.versionUuid)
                assertEquals(index + 1, line.lineOrder)
                assertEquals(row.startTimeMs, line.startTimeMs)
                assertEquals(row.explicitEndTimeMs, line.rawEndTimeMs)
                assertEquals(row.normalizedOriginal, line.normalizedText)
                assertEquals(row.translationText, line.translationText)
                assertEquals(
                    if (row.translationText != null) row.translationRow else null,
                    line.translationRow,
                )
                assertEquals(row.rawLineNumber, line.rawLineNumber)
                assertEquals(row.rawSourceRow, line.rawText)
                assertTrue(line.lineKey.isNotBlank())
            }
            assertEquals(lines.map { it.lyricLineId }.distinct().size, lines.size)
            assertEquals("你好", lines.first().translationText)
            assertEquals(2, lines.first().translationRow)
            assertEquals(3_000L, lines.first().endTimeMs)
            assertEquals(40_000L, lines.last().endTimeMs)

            // Ticket 19 guarded activation: active pointer + language projection.
            val state = db.trackLyricStateDao().stateFor(song)!!
            assertEquals(added.versionUuid, state.activeVersionUuid)
            assertFalse("showTranslations is a Song preference", state.showTranslations)
            val trackAfter = db.trackDao().findByExternalUuid(external)!!
            assertEquals(trackBefore.copy(primaryLanguage = "ja", isMixedLanguage = true), trackAfter)

            // No new Song or media row; predecessor and other Song stay intact.
            assertEquals(mediaBefore, db.trackDao().mediaSourcesForTrack(song))
            assertEquals(legacyLinesBefore, db.lexemeDao().lyricLinesForVersion(song, external))
            assertNull(db.lyricVersionSourceDao().sourceFor(external))
            assertEquals(1, rawCount(db, "SELECT COUNT(*) FROM tracks WHERE externalUuid = '$external'"))
            assertEquals(1, rawCount(db, "SELECT COUNT(*) FROM media_sources WHERE trackId = $song"))
            assertEquals(otherBefore, snapshot(db, otherSong, otherExternal, otherSong, otherExternal))

            // Close and reopen: the new version, its source, lines and active
            // choice survive; so do the Song identity and recording row.
            db.close()
            db = openDatabase(dbName)
            val reopenedSource = roomSource(db)
            assertEquals(
                LyricVersionAddOutcome.ReuseOffered(added.versionUuid, "新增歌词.lrc"),
                reopenedSource.addVersion(song, added.versionUuid, reviewed),
            )
            val reopened = db.lyricVersionDao().versionFor(song, added.versionUuid)!!
            assertEquals(version, reopened)
            assertEquals(sourceText, db.lyricVersionSourceDao().sourceFor(added.versionUuid))
            assertEquals(lines, db.lexemeDao().lyricLinesForVersion(song, added.versionUuid))
            assertEquals(added.versionUuid, db.trackLyricStateDao().activeVersionUuid(song))
            assertEquals("song-identity-uuid", db.trackDao().findByExternalUuid(external)!!.externalUuid)
            assertEquals(mediaBefore, db.trackDao().mediaSourcesForTrack(song))
        }

    @Test
    fun exactMatchOffersInactiveVersionWithoutWritingAndActivatesOnlyAfterChoice() = runBlocking {
        val db = openDatabase(newFileDatabaseName())
        val external = "song-inactive-match"
        val song = seedSong(db, external = external)
        val other = seedSong(db, external = "other-match")
        val source = roomSource(db)
        val reviewed = reviewed(fileName = "第一版.lrc", language = "en")

        val added = source.addVersion(song, external, reviewed) as LyricVersionAddOutcome.Added
        val newUuid = added.versionUuid
        // Return to the predecessor so the matching version is inactive.
        assertEquals(
            LyricVersionSwitchOutcome.Switched(external, "原有歌词"),
            source.switchVersion(song, newUuid, external),
        )
        assertEquals(external, db.trackLyricStateDao().activeVersionUuid(song))

        val beforeOffer = snapshot(db, song, external, other, "other-match")
        // Inactive versions are compared: the exact match is offered and
        // nothing is written or activated before the learner chooses.
        assertEquals(
            LyricVersionAddOutcome.ReuseOffered(newUuid, "第一版.lrc"),
            source.addVersion(song, external, reviewed),
        )
        assertEquals(beforeOffer, snapshot(db, song, external, other, "other-match"))
        assertEquals(2, db.lyricVersionDao().countForTrack(song))
        assertEquals(external, db.trackLyricStateDao().activeVersionUuid(song))

        // Confirming the reusable version uses Ticket 19's guarded switch.
        assertEquals(
            LyricVersionSwitchOutcome.Switched(newUuid, "第一版.lrc"),
            source.switchVersion(song, external, newUuid),
        )
        assertEquals(newUuid, db.trackLyricStateDao().activeVersionUuid(song))
        assertEquals(2, db.lyricVersionDao().countForTrack(song))
        assertEquals("en", db.trackDao().findByExternalUuid(external)!!.primaryLanguage)

        // Re-offering the already active version still writes nothing.
        val beforeActiveOffer = snapshot(db, song, external, other, "other-match")
        assertEquals(
            LyricVersionAddOutcome.ReuseOffered(newUuid, "第一版.lrc"),
            source.addVersion(song, newUuid, reviewed),
        )
        assertEquals(beforeActiveOffer, snapshot(db, song, external, other, "other-match"))
    }

    @Test
    fun versionInsertedAfterPreflightIsReusedByTransactionalLateMatch() = runBlocking {
        val dbName = newFileDatabaseName()
        val db = openDatabase(dbName)
        val external = "song-late-match"
        val song = seedSong(db, external = external)
        val reviewed = reviewed(fileName = "late-match.lrc")
        val delegate = db.lyricVersionDao()
        var fingerprintLookupCount = 0
        val racingDao = object : LyricVersionDao by delegate {
            override suspend fun versionUuidsWithFingerprint(
                trackId: Long,
                fingerprint: String,
            ): List<String> {
                val matches = delegate.versionUuidsWithFingerprint(trackId, fingerprint)
                fingerprintLookupCount += 1
                if (fingerprintLookupCount == 1) {
                    assertTrue("preflight starts without a matching version", matches.isEmpty())
                    // Insert immediately after the preflight lookup returned
                    // empty and before addVersion starts its write transaction.
                    insertVerifiedCandidate(
                        db,
                        song,
                        "late-match-version",
                        reviewed,
                        displayName = "late-match.lrc",
                    )
                }
                return matches
            }
        }
        val outcome = roomSource(db, racingDao).addVersion(song, external, reviewed)
        assertEquals("preflight and late check both scan candidates", 2, fingerprintLookupCount)
        assertEquals(
            LyricVersionAddOutcome.ReuseOffered("late-match-version", "late-match.lrc"),
            outcome,
        )
        assertEquals(2, db.lyricVersionDao().countForTrack(song))
        assertEquals(external, db.trackLyricStateDao().activeVersionUuid(song))
        assertEquals(reviewed.sourceText, db.lyricVersionSourceDao().sourceFor("late-match-version"))
        val lineIds = db.lexemeDao()
            .lyricLinesForVersion(song, "late-match-version")
            .map { it.lyricLineId }
        assertEquals(
            reviewed.rows.size,
            lineIds.size,
        )
        db.close()
        val reopened = openDatabase(dbName)
        assertEquals(2, reopened.lyricVersionDao().countForTrack(song))
        assertEquals(external, reopened.trackLyricStateDao().activeVersionUuid(song))
        assertEquals(reviewed.sourceText, reopened.lyricVersionSourceDao().sourceFor("late-match-version"))
        assertEquals(
            lineIds,
            reopened.lexemeDao()
                .lyricLinesForVersion(song, "late-match-version")
                .map { it.lyricLineId },
        )
    }

    @Test
    fun sameOutputWithAnotherRuleReusesButTranslationOrLanguageChangeCreatesVersions() = runBlocking {
        val db = openDatabase(newFileDatabaseName())
        val source = roomSource(db)
        val external = "song-rule-matrix"
        val song = seedSong(db, external = external)
        val plainSource = "[00:01.00]Hello\n[00:03.00]World\n"
        val tabReviewed = reviewed(
            source = plainSource,
            fileName = "规则无关.lrc",
            rule = LYRIC_SPLIT_RULE_TAB,
            language = "en",
        )
        val added = source.addVersion(song, external, tabReviewed) as LyricVersionAddOutcome.Added
        val versionUuid = added.versionUuid
        val before = snapshot(db, song, external, song, external)

        // Same source and output, another rule: reuse the stored version.
        val noneReviewed = reviewed(
            source = plainSource,
            fileName = "规则无关.lrc",
            rule = LYRIC_SPLIT_RULE_NONE,
            language = "en",
        )
        assertEquals(tabReviewed.contentFingerprint, noneReviewed.contentFingerprint)
        assertEquals(
            LyricVersionAddOutcome.ReuseOffered(versionUuid, "规则无关.lrc"),
            source.addVersion(song, versionUuid, noneReviewed),
        )
        assertEquals(before, snapshot(db, song, external, song, external))
        assertEquals(2, db.lyricVersionDao().countForTrack(song))

        // Translation-only difference (same originals and timing, different
        // translation) has another digest and creates a distinct version.
        val firstSource = "[00:01.00]Hello\t你好\n[00:03.00]World\n"
        val translated = reviewed(
            source = firstSource,
            fileName = "译法一.lrc",
            rule = LYRIC_SPLIT_RULE_TAB,
            language = "en",
        )
        val secondTranslation = reviewed(
            source = "[00:01.00]Hello\t您好\n[00:03.00]World\n",
            fileName = "译法二.lrc",
            rule = LYRIC_SPLIT_RULE_TAB,
            language = "en",
        )
        assertNotEquals(translated.contentFingerprint, secondTranslation.contentFingerprint)
        val song2 = seedSong(db, external = "song-translation")
        val firstAdded = source.addVersion(song2, "song-translation", translated)
            as LyricVersionAddOutcome.Added
        assertEquals(
            translated.rows.map { it.normalizedOriginal },
            secondTranslation.rows.map { it.normalizedOriginal },
        )
        val secondAdded = source.addVersion(song2, firstAdded.versionUuid, secondTranslation)
            as LyricVersionAddOutcome.Added
        assertNotEquals(firstAdded.versionUuid, secondAdded.versionUuid)
        assertEquals(3, db.lyricVersionDao().countForTrack(song2))
        assertEquals(
            "你好",
            db.lexemeDao().lyricLinesForVersion(song2, firstAdded.versionUuid).first().translationText,
        )
        assertEquals(
            "您好",
            db.lexemeDao().lyricLinesForVersion(song2, secondAdded.versionUuid).first().translationText,
        )
        assertEquals(secondAdded.versionUuid, db.trackLyricStateDao().activeVersionUuid(song2))

        // Corrected language: same digest/source/output, but the stored
        // confirmed language differs, so a distinct version is created.
        val corrected = reviewed(
            source = firstSource,
            fileName = "改日语.lrc",
            rule = LYRIC_SPLIT_RULE_TAB,
            language = "ja",
            mixed = true,
        )
        assertEquals(translated.contentFingerprint, corrected.contentFingerprint)
        val song3 = seedSong(db, external = "song-language")
        val originalLang = source.addVersion(song3, "song-language", translated)
            as LyricVersionAddOutcome.Added
        val correctedAdded = source.addVersion(song3, originalLang.versionUuid, corrected)
            as LyricVersionAddOutcome.Added
        assertNotEquals(originalLang.versionUuid, correctedAdded.versionUuid)
        val originalVersion = db.lyricVersionDao().versionFor(song3, originalLang.versionUuid)!!
        val correctedVersion = db.lyricVersionDao().versionFor(song3, correctedAdded.versionUuid)!!
        assertEquals(translated.contentFingerprint, originalVersion.contentFingerprint)
        assertEquals(corrected.contentFingerprint, correctedVersion.contentFingerprint)
        assertEquals(translated.contentFingerprint, correctedVersion.contentFingerprint)
        assertEquals("en", originalVersion.primaryLanguage)
        assertFalse(originalVersion.isMixedLanguage)
        assertEquals("ja", correctedVersion.primaryLanguage)
        assertTrue(correctedVersion.isMixedLanguage)
        assertEquals(3, db.lyricVersionDao().countForTrack(song3))
        assertEquals(correctedAdded.versionUuid, db.trackLyricStateDao().activeVersionUuid(song3))
        val song3Track = db.trackDao().findByExternalUuid("song-language")!!
        assertEquals("ja", song3Track.primaryLanguage)
        assertTrue(song3Track.isMixedLanguage)
        // Per-line languages stay the independent original-script detection.
        assertEquals("en", db.lexemeDao().lyricLinesForVersion(song3, originalLang.versionUuid).first().language)
        assertEquals("en", db.lexemeDao().lyricLinesForVersion(song3, correctedAdded.versionUuid).first().language)

        // A different literal separator changing only the translation choice
        // on the same source also creates its own version.
        val customSeparatorSource = "[00:01.00]Hello | 你好\n[00:03.00]World\n"
        val pipeReviewed = reviewed(
            source = customSeparatorSource,
            fileName = "竖线.lrc",
            rule = LYRIC_SPLIT_RULE_CUSTOM,
            separator = "|",
            language = "en",
        )
        val song4 = seedSong(db, external = "song-separator")
        val pipeAdded = source.addVersion(song4, "song-separator", pipeReviewed)
            as LyricVersionAddOutcome.Added
        val storedPipe = db.lyricVersionDao().versionFor(song4, pipeAdded.versionUuid)!!
        assertEquals(LYRIC_SPLIT_RULE_CUSTOM, storedPipe.splitRule)
        assertEquals("|", storedPipe.separator)
        val spaceSeparatorReviewed = reviewed(
            source = "[00:01.00]Hello 你好\n[00:03.00]World\n",
            fileName = "空格.lrc",
            rule = LYRIC_SPLIT_RULE_CUSTOM,
            separator = " ",
            language = "en",
        )
        val spaceAdded = source.addVersion(song4, pipeAdded.versionUuid, spaceSeparatorReviewed)
            as LyricVersionAddOutcome.Added
        assertNotEquals(pipeAdded.versionUuid, spaceAdded.versionUuid)
        assertEquals(
            " ",
            db.lyricVersionDao().versionFor(song4, spaceAdded.versionUuid)!!.separator,
        )
        assertEquals(3, db.lyricVersionDao().countForTrack(song4))
    }

    @Test
    fun unknownLegacyIdentityOrUnverifiedStoredContentNeverReuses() = runBlocking {
        val db = openDatabase(newFileDatabaseName())
        val source = roomSource(db)
        val reviewed = reviewed(fileName = "核对.lrc", language = "en")

        // 1) Legacy version: even an identical stored source/output with null
        // identity is unknown, not a verified match.
        val legacyExternal = "song-legacy-unknown"
        val legacySong = seedSong(db, external = legacyExternal, withLegacyLines = false)
        db.lyricVersionSourceDao().saveSource(legacyExternal, reviewed.sourceText)
        db.trackDao().insertLyricLinesForVersion(
            legacySong,
            legacyExternal,
            LyricLineImportMapper.from(reviewed, durationMs = 40_000L, versionUuid = legacyExternal),
        )
        assertNull(db.lyricVersionDao().versionFor(legacySong, legacyExternal)!!.contentFingerprint)
        val legacyResult = source.addVersion(legacySong, legacyExternal, reviewed)
        assertTrue(legacyResult is LyricVersionAddOutcome.Added)
        assertEquals(2, db.lyricVersionDao().countForTrack(legacySong))
        assertNull(db.lyricVersionDao().versionFor(legacySong, legacyExternal)!!.contentFingerprint)
        assertEquals(
            legacyExternal,
            db.lyricVersionDao().versionsForTrack(legacySong).single { it.contentFingerprint == null }.versionUuid,
        )

        // 2) Same fingerprint but stored source differs only by newline form:
        // the digest normalizes CRLF, so exact stored source verification
        // must reject it and create a fresh version instead.
        val crlfExternal = "song-source-mismatch"
        val crlfSong = seedSong(db, external = crlfExternal, withLegacyLines = false)
        insertVerifiedCandidate(
            db,
            crlfSong,
            versionUuid = "v-crlf",
            reviewed = reviewed,
            storedSource = reviewed.sourceText.replace("\n", "\r\n"),
        )
        val crlfResult = source.addVersion(crlfSong, crlfExternal, reviewed)
        assertTrue(crlfResult is LyricVersionAddOutcome.Added)
        val crlfNew = crlfResult as LyricVersionAddOutcome.Added
        assertNotEquals("v-crlf", crlfNew.versionUuid)
        assertEquals(3, db.lyricVersionDao().countForTrack(crlfSong))
        assertEquals(
            reviewed.sourceText.replace("\n", "\r\n"),
            db.lyricVersionSourceDao().sourceFor("v-crlf"),
        )

        // 3) Same fingerprint/source/language but stored output differs:
        // verify stored lines before reuse.
        val outputExternal = "song-output-mismatch"
        val outputSong = seedSong(db, external = outputExternal, withLegacyLines = false)
        insertVerifiedCandidate(
            db,
            outputSong,
            versionUuid = "v-output",
            reviewed = reviewed,
            mutateLines = { lines ->
                lines.mapIndexed { index, line ->
                    if (index == 0) {
                        line.copy(normalizedText = "Hello!", rawText = "[00:01.00]Hello!\t你好")
                    } else {
                        line
                    }
                }
            },
        )
        val outputResult = source.addVersion(outputSong, outputExternal, reviewed)
        assertTrue(outputResult is LyricVersionAddOutcome.Added)
        assertEquals(3, db.lyricVersionDao().countForTrack(outputSong))

        // 4) Matching fingerprint/lines without a stored source row: missing
        // source is never a verified match.
        val missingExternal = "song-source-missing"
        val missingSong = seedSong(db, external = missingExternal, withLegacyLines = false)
        insertVerifiedCandidate(
            db,
            missingSong,
            versionUuid = "v-nosource",
            reviewed = reviewed,
            storeSource = false,
        )
        val missingResult = source.addVersion(missingSong, missingExternal, reviewed)
        assertTrue(missingResult is LyricVersionAddOutcome.Added)
        assertNotEquals("v-nosource", (missingResult as LyricVersionAddOutcome.Added).versionUuid)
        assertNull(db.lyricVersionSourceDao().sourceFor("v-nosource"))
        assertEquals(3, db.lyricVersionDao().countForTrack(missingSong))
    }

    private suspend fun insertVerifiedCandidate(
        db: LyricAutopsyDatabase,
        song: Long,
        versionUuid: String,
        reviewed: ReviewedLyrics,
        storedSource: String = reviewed.sourceText,
        storeSource: Boolean = true,
        displayName: String = "候选.lrc",
        mutateLines: (List<LyricLineEntity>) -> List<LyricLineEntity> = { it },
    ) {
        db.trackDao().insertLyricVersion(
            LyricVersionEntity(
                versionUuid = versionUuid,
                trackId = song,
                displayName = displayName,
                fileName = "候选.lrc",
                primaryLanguage = reviewed.primaryLanguage,
                isMixedLanguage = reviewed.isMixedLanguage,
                splitRule = reviewed.splitRule,
                separator = reviewed.separator,
                contentFingerprint = reviewed.contentFingerprint,
                createdAt = 1_000L,
            ),
        )
        if (storeSource) {
            db.lyricVersionSourceDao().saveSource(versionUuid, storedSource)
        }
        val lines = mutateLines(
            LyricLineImportMapper.from(reviewed, durationMs = 40_000L, versionUuid = versionUuid),
        )
        db.trackDao().insertLyricLinesForVersion(song, versionUuid, lines)
    }

    @Test
    fun staleSelectionIsRejectedWithoutWritesAndRepeatedSubmissionNeverDuplicates() = runBlocking {
        val dbName = newFileDatabaseName()
        var db = openDatabase(dbName)
        val external = "song-stale"
        val song = seedSong(db, external = external)
        val otherExternal = "other-stale"
        val other = seedSong(db, external = otherExternal)
        val source = roomSource(db)
        val first = reviewed(fileName = "第一版.lrc", language = "en")
        val second = reviewed(
            source = "[00:01.00]Another\t另一句\n[00:04.00]End\n",
            fileName = "第二版.lrc",
            language = "en",
        )

        val added = source.addVersion(song, external, first) as LyricVersionAddOutcome.Added
        val versionsAfterFirst = snapshot(db, song, external, other, otherExternal)

        // Expected active is now stale (displayed predecessor was replaced).
        assertEquals(
            LyricVersionAddOutcome.Rejected(LYRIC_VERSION_ADD_STALE_ERROR),
            source.addVersion(song, external, second),
        )
        assertEquals(versionsAfterFirst, snapshot(db, song, external, other, otherExternal))
        assertEquals(2, db.lyricVersionDao().countForTrack(song))

        // Repeated submission of the already committed request: same stale
        // expected selection cannot add a second copy.
        assertEquals(
            LyricVersionAddOutcome.Rejected(LYRIC_VERSION_ADD_STALE_ERROR),
            source.addVersion(song, external, first),
        )
        assertEquals(2, db.lyricVersionDao().countForTrack(song))
        assertEquals(versionsAfterFirst, snapshot(db, song, external, other, otherExternal))

        // Submitting the same content again against the new active version
        // offers that version and writes nothing.
        assertEquals(
            LyricVersionAddOutcome.ReuseOffered(added.versionUuid, "第一版.lrc"),
            source.addVersion(song, added.versionUuid, first),
        )
        assertEquals(versionsAfterFirst, snapshot(db, song, external, other, otherExternal))

        // Invalid targets/selection are rejected before any write.
        assertEquals(
            LyricVersionAddOutcome.Rejected(LYRIC_VERSION_ADD_MISSING_ERROR),
            source.addVersion(0L, added.versionUuid, second),
        )
        assertEquals(
            LyricVersionAddOutcome.Rejected(LYRIC_VERSION_ADD_MISSING_ERROR),
            source.addVersion(9_999L, added.versionUuid, second),
        )
        assertEquals(
            LyricVersionAddOutcome.Rejected(LYRIC_VERSION_ADD_MISSING_ERROR),
            source.addVersion(song, "   ", second),
        )
        assertEquals(versionsAfterFirst, snapshot(db, song, external, other, otherExternal))

        // A genuinely different review against the current selection commits
        // once; repeating its old request again is stale and adds nothing.
        val secondAdded = source.addVersion(song, added.versionUuid, second)
            as LyricVersionAddOutcome.Added
        assertEquals(3, db.lyricVersionDao().countForTrack(song))
        val afterSecond = snapshot(db, song, external, other, otherExternal)
        assertEquals(
            LyricVersionAddOutcome.Rejected(LYRIC_VERSION_ADD_STALE_ERROR),
            source.addVersion(song, added.versionUuid, second),
        )
        assertEquals(afterSecond, snapshot(db, song, external, other, otherExternal))

        // Reopen keeps all three versions, their exact sources and active state.
        db.close()
        db = openDatabase(dbName)
        val reopenedSource = roomSource(db)
        assertEquals(3, db.lyricVersionDao().countForTrack(song))
        assertEquals(secondAdded.versionUuid, db.trackLyricStateDao().activeVersionUuid(song))
        assertEquals(first.sourceText, db.lyricVersionSourceDao().sourceFor(added.versionUuid))
        assertEquals(second.sourceText, db.lyricVersionSourceDao().sourceFor(secondAdded.versionUuid))
        assertEquals(
            second.rows.size,
            db.lexemeDao().lyricLinesForVersion(song, secondAdded.versionUuid).size,
        )
        assertEquals(
            LyricVersionAddOutcome.ReuseOffered(secondAdded.versionUuid, "第二版.lrc"),
            reopenedSource.addVersion(song, secondAdded.versionUuid, second),
        )
    }

    @Test
    fun injectedFailureAfterLineInsertsRollsBackEverythingAndRetrySucceedsThenBackupExportsBoth() =
        runBlocking {
            val dbName = newFileDatabaseName()
            var db = openDatabase(dbName)
            val external = "song-rollback"
            val song = seedSong(db, external = external)
            val other = seedSong(db, external = "other-rollback")
            assertEquals(1, db.trackLyricStateDao().setShowTranslations(song, false))
            val source = roomSource(db)
            val reviewed = reviewed(fileName = "回滚版.lrc", language = "ja", mixed = true)
            val before = snapshot(db, song, external, other, "other-rollback")

            // Inject a storage failure at guarded activation, after version,
            // source and lines were inserted inside the same transaction.
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER inject_add_activation_fail " +
                    "BEFORE UPDATE ON track_lyric_state " +
                    "BEGIN SELECT RAISE(ABORT, 'injected activation failure'); END",
            )
            val failed = runCatching { source.addVersion(song, external, reviewed) }
            assertTrue("activation failure must propagate", failed.isFailure)
            assertEquals("no orphan version", before, snapshot(db, song, external, other, "other-rollback"))
            assertEquals(1, rawCount(db, "SELECT COUNT(*) FROM lyric_versions WHERE trackId = $song"))
            assertEquals(
                0,
                rawCount(
                    db,
                    "SELECT COUNT(*) FROM lyric_version_sources WHERE versionUuid IN " +
                        "(SELECT versionUuid FROM lyric_versions WHERE trackId = $song) " +
                        "AND versionUuid <> '$external'",
                ),
            )
            assertEquals(
                1,
                rawCount(db, "SELECT COUNT(*) FROM lyric_lines WHERE trackId = $song"),
            )
            assertEquals(external, db.trackLyricStateDao().activeVersionUuid(song))
            assertFalse(db.trackLyricStateDao().stateFor(song)!!.showTranslations)
            assertEquals("en", db.trackDao().findByExternalUuid(external)!!.primaryLanguage)
            assertFalse(db.trackDao().findByExternalUuid(external)!!.isMixedLanguage)
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER inject_add_activation_fail")

            // Retry after the failure commits exactly one fresh version.
            val added = source.addVersion(song, external, reviewed) as LyricVersionAddOutcome.Added
            assertEquals(2, db.lyricVersionDao().countForTrack(song))
            assertEquals(added.versionUuid, db.trackLyricStateDao().activeVersionUuid(song))
            assertFalse(db.trackLyricStateDao().stateFor(song)!!.showTranslations)
            assertEquals("ja", db.trackDao().findByExternalUuid(external)!!.primaryLanguage)
            assertTrue(db.trackDao().findByExternalUuid(external)!!.isMixedLanguage)

            // A second injected failure in the language projection update
            // (after version/source/lines and state update) also rolls back.
            val reviewedNext = reviewed(
                source = "[00:01.00]Next\t下一句\n[00:05.00]Last\n",
                fileName = "投影失败.lrc",
                language = "en",
            )
            val beforeSecond = snapshot(db, song, external, other, "other-rollback")
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER inject_add_projection_fail " +
                    "BEFORE UPDATE ON tracks " +
                    "BEGIN SELECT RAISE(ABORT, 'injected projection failure'); END",
            )
            val failedSecond = runCatching { source.addVersion(song, added.versionUuid, reviewedNext) }
            assertTrue(failedSecond.isFailure)
            assertEquals(
                "no orphan version after projection failure",
                beforeSecond,
                snapshot(db, song, external, other, "other-rollback"),
            )
            assertEquals(2, db.lyricVersionDao().countForTrack(song))
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER inject_add_projection_fail")

            val second = source.addVersion(song, added.versionUuid, reviewedNext)
                as LyricVersionAddOutcome.Added
            assertEquals(3, db.lyricVersionDao().countForTrack(song))
            assertEquals(second.versionUuid, db.trackLyricStateDao().activeVersionUuid(song))

            // Reopen and export the backup track/version sections: both the new
            // version and its predecessor (with exact sources/lines) are there.
            db.close()
            db = openDatabase(dbName)
            val backup = RoomMigrationTrackExportSource(db.migrationTrackExportDao()).snapshot()
            val exportedTrack = backup.tracks.single { it.externalUuid == external }
            assertEquals(second.versionUuid, exportedTrack.activeVersionUuid)
            assertFalse(exportedTrack.showTranslations)
            val exportedVersions = backup.lyricVersions.filter { it.trackUuid == external }
            assertEquals(3, exportedVersions.size)
            val exportedLegacy = exportedVersions.single { it.versionUuid == external }
            assertEquals("原有歌词", exportedLegacy.displayName)
            assertNull(exportedLegacy.sourceText)
            val exportedFirst = exportedVersions.single { it.versionUuid == added.versionUuid }
            assertEquals("回滚版.lrc", exportedFirst.displayName)
            assertEquals(reviewed.sourceText, exportedFirst.sourceText)
            assertEquals(reviewed.contentFingerprint, exportedFirst.contentFingerprint)
            val exportedSecond = exportedVersions.single { it.versionUuid == second.versionUuid }
            assertEquals("投影失败.lrc", exportedSecond.displayName)
            assertEquals(reviewedNext.sourceText, exportedSecond.sourceText)
            val exportedLines = backup.lyricLines.filter { it.trackUuid == external }
            assertEquals(1 + reviewed.rows.size + reviewedNext.rows.size, exportedLines.size)
            assertEquals(
                reviewed.rows.size,
                exportedLines.count { it.versionUuid == added.versionUuid },
            )
            assertEquals(
                reviewedNext.rows.size,
                exportedLines.count { it.versionUuid == second.versionUuid },
            )
            assertTrue(
                exportedLines.any {
                    it.versionUuid == added.versionUuid && it.translationText == "你好"
                },
            )
            assertNotNull(db.lyricVersionSourceDao().sourceFor(added.versionUuid))

            // The full v2 backup package also carries the new version and its
            // predecessor with exact sources, without any audio copy.
            val packager = MigrationAudioPackager(
                source = RoomMigrationAudioExportSource(db.migrationAudioExportDao()),
                reader = object : MigrationAudioReader {
                    override fun displayName(locator: String): String? = "missing.flac"
                    override fun byteSize(locator: String): Long? = null
                    override fun open(locator: String): InputStream? = null
                },
            )
            val assembler = MigrationPackageAssembler(
                tracks = RoomMigrationTrackExportSource(db.migrationTrackExportDao()),
                lexemes = RoomMigrationLexemeExportSource(db.migrationLexemeExportDao()),
                userContent = RoomMigrationUserContentExportSource(
                    db.migrationUserContentExportDao(),
                ),
                review = RoomMigrationReviewExportSource(db.migrationReviewExportDao()),
                grammar = RoomMigrationGrammarExportSource(db.migrationGrammarExportDao()),
                audio = packager,
                appIdentity = MigrationAppIdentity("1.20.0-ticket20", 1_200L),
                now = { 1_700_000_010_000L },
                practiceClips = RoomMigrationPracticeClipExportSource(
                    db.migrationPracticeClipExportDao(),
                ),
            )
            val assembled = assembler.assemble(MigrationMediaPolicy.METADATA_ONLY)
            val packageValue = (assembled as MigrationPackageAssemblyResult.Ready)
                .assembly.packageValue
            val backedUpVersions = MigrationTrackExport.decodeLyricVersions(
                packageValue.sections.getValue(MigrationSections.LYRIC_VERSIONS),
            )
            val backedUpForSong = backedUpVersions.filter { it.trackUuid == external }
            assertEquals(
                setOf(external, added.versionUuid, second.versionUuid),
                backedUpForSong.map { it.versionUuid }.toSet(),
            )
            assertEquals(
                reviewed.sourceText,
                backedUpForSong.single { it.versionUuid == added.versionUuid }.sourceText,
            )
            assertEquals(
                reviewedNext.sourceText,
                backedUpForSong.single { it.versionUuid == second.versionUuid }.sourceText,
            )
            assertNull(backedUpForSong.single { it.versionUuid == external }.sourceText)
        }
}
