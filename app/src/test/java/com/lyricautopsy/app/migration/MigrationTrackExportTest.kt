package com.lyricautopsy.app.migration

import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T16.2 — the data sections of the complete local migration package.
 *
 * These tests are pure Kotlin: no Android, no Room, no file. They read the
 * encoded section text back with the project's own JSON reader, so the checks
 * describe what a later importer (or a human reading the backup) actually sees.
 */
class MigrationTrackExportTest {
    // -----------------------------------------------------------------
    // AC1 — UUIDs, metadata and media sources are preserved
    // -----------------------------------------------------------------

    @Test
    fun `AC1 exported tracks keep UUID metadata and media sources with no local row ids`() {
        val track = sampleTrack()
        val text = MigrationTrackExport.encodeTracks(listOf(track))
        val decoded = MigrationTrackExport.decodeTracks(text).single()

        assertEquals(track, decoded)
        assertEquals(TRACK_UUID, decoded.externalUuid)
        assertEquals("Song A", decoded.title)
        assertEquals("Artist A", decoded.artist)
        assertEquals(210_000L, decoded.durationMs)
        assertEquals("en", decoded.primaryLanguage)
        assertTrue(decoded.isMixedLanguage)
        assertEquals("fingerprint-a", decoded.sourceFingerprint)
        assertEquals(1_700_000_000_000L, decoded.createdAt)

        val source = decoded.mediaSources.single()
        assertEquals("LOCAL_FILE", source.sourceKind)
        assertEquals(MEDIA_URI, source.locator.value)
        assertEquals("HEALTHY", source.healthState)
        assertEquals("GRANTED_URI", source.permissionState)
        assertEquals("read=1", source.permissionDetail)
        assertEquals(1_700_000_001_000L, source.createdAt)

        // Identity must be the stable UUID; local auto-increment ids never ship.
        listOf("\"trackId\"", "\"mediaSourceId\"", "\"id\"").forEach { forbidden ->
            assertFalse("exported a local row id: $forbidden", text.contains(forbidden))
        }
        val trackObject = (Json.parse(text) as JsonValue.Arr).items.single() as JsonValue.Obj
        listOf(
            "externalUuid", "title", "artist", "durationMs", "primaryLanguage",
            "isMixedLanguage", "sourceFingerprint", "createdAt", "mediaSources",
        ).forEach { key ->
            assertTrue("missing exported track field '$key'", trackObject.entries.containsKey(key))
        }
        val sourceObject = (trackObject.entries["mediaSources"] as JsonValue.Arr).items.single()
            as JsonValue.Obj
        listOf(
            "sourceKind", "locator", "healthState", "permissionState",
            "permissionDetail", "createdAt",
        ).forEach { key ->
            assertTrue("missing exported media source field '$key'", sourceObject.entries.containsKey(key))
        }
    }

    // -----------------------------------------------------------------
    // AC2 — raw and normalized lyrics are preserved as separate layers
    // -----------------------------------------------------------------

    @Test
    fun `AC2 raw and normalized keys are both written into every lyric line object`() {
        val text = MigrationTrackExport.encodeLyricLines(sampleLines())
        val lineObject = (Json.parse(text) as JsonValue.Arr).items.first() as JsonValue.Obj

        listOf(
            "rawText", "rawStartTimeMs", "rawEndTimeMs", "rawLineNumber",
            "normalizedText", "startTimeMs", "endTimeMs", "lineKey", "language",
        ).forEach { key ->
            assertTrue("missing lyric field '$key'", lineObject.entries.containsKey(key))
        }
    }

    @Test
    fun `AC2 lyric lines keep raw text timing line number normalized text key and language`() {
        val text = MigrationTrackExport.encodeLyricLines(sampleLines())
        val decoded = MigrationTrackExport.decodeLyricLines(text)

        assertEquals(sampleLines(), decoded)
        val rawLine = decoded.first()
        assertEquals(TRACK_UUID, rawLine.trackUuid)
        assertEquals("en|raw line|1", rawLine.lineKey)
        assertEquals("en", rawLine.language)
        assertEquals("[00:12.00]raw line", rawLine.rawText)
        assertEquals(12_000L, rawLine.rawStartTimeMs)
        assertEquals(15_000L, rawLine.rawEndTimeMs)
        assertEquals(7, rawLine.rawLineNumber)
        assertEquals("raw line", rawLine.normalizedText)
        assertEquals(12_500L, rawLine.startTimeMs)
        assertEquals(16_000L, rawLine.endTimeMs)

        // A raw value must never be silently replaced by the normalized one.
        assertNotEquals(rawLine.rawText, rawLine.normalizedText)
        assertNotEquals(rawLine.rawStartTimeMs, rawLine.startTimeMs)
        assertNotEquals(rawLine.rawEndTimeMs, rawLine.endTimeMs)
        assertEquals(2, decoded.size)
    }

    // -----------------------------------------------------------------
    // AC3 — timing source and correction layers are preserved
    // -----------------------------------------------------------------

    @Test
    fun `AC3 timing source validity and inline timing are preserved verbatim`() {
        val lines = MigrationTrackExport.decodeLyricLines(
            MigrationTrackExport.encodeLyricLines(sampleLines()),
        )
        val derived = lines.first()
        assertEquals("DERIVED", derived.timingSource)
        assertEquals("INVALID_TIMING", derived.validityState)
        assertEquals("[0,120]|[1,340]", derived.inlineTimingMs)

        val raw = lines.last()
        assertEquals("RAW", raw.timingSource)
        assertEquals("VALID", raw.validityState)
        assertEquals(null, raw.inlineTimingMs)
        assertEquals(null, raw.rawEndTimeMs)

        // A DERIVED row must not be rewritten into RAW (or vice versa), and an
        // invalid row must stay invalid: no layer is computed during export.
        assertNotEquals(derived.timingSource, raw.timingSource)
        assertNotEquals(derived.validityState, raw.validityState)
    }

    // -----------------------------------------------------------------
    // AC4 — local URIs are never presented as portable paths
    // -----------------------------------------------------------------

    @Test
    fun `AC4 local content URI is exported as non portable and requires relink`() {
        val text = MigrationTrackExport.encodeTracks(listOf(sampleTrack()))
        val track = (Json.parse(text) as JsonValue.Arr).items.single() as JsonValue.Obj
        val source = (track.entries["mediaSources"] as JsonValue.Arr).items.single() as JsonValue.Obj
        val locator = source.entries["locator"] as JsonValue.Obj

        assertEquals(MEDIA_URI, (locator.entries["value"] as JsonValue.Str).value)
        assertEquals("LOCAL_CONTENT_URI", (locator.entries["locatorKind"] as JsonValue.Str).value)
        assertEquals(false, (locator.entries["portable"] as JsonValue.Bool).value)
        assertEquals(true, (locator.entries["relinkRequired"] as JsonValue.Bool).value)
        assertTrue((locator.entries["note"] as JsonValue.Str).value.isNotBlank())

        // No fabricated filesystem path may be smuggled in as a portable value.
        listOf("\"path\"", "\"portablePath\"", "\"filePath\"", "/storage/emulated").forEach { forbidden ->
            assertFalse("fabricated portable path: $forbidden", text.contains(forbidden))
        }
        assertTrue(MEDIA_URI.startsWith("content://"))
    }

    @Test
    fun `AC4 every local locator kind stays non portable`() {
        val content = MigrationTrackExport.exportedLocator("content://media/external/audio/1")
        val file = MigrationTrackExport.exportedLocator("file:///sdcard/song.mp3")
        val bare = MigrationTrackExport.exportedLocator("Music/song.mp3")

        assertEquals("LOCAL_CONTENT_URI", content.locatorKind)
        assertEquals("LOCAL_FILE_URI", file.locatorKind)
        assertEquals("LOCAL_PATH", bare.locatorKind)
        listOf(content, file, bare).forEach { locator ->
            assertFalse(locator.portable)
            assertTrue(locator.relinkRequired)
            assertTrue(locator.note.isNotBlank())
        }
    }

    // -----------------------------------------------------------------
    // Review fixes — a hand-edited package must not be believed blindly
    // -----------------------------------------------------------------

    @Test
    fun `AC4 decode rejects a local locator falsely marked portable`() {
        // A hand-edited backup can claim that a device-bound content URI is
        // portable; a future importer must not take that claim at face value.
        val lie = """
            [{
              "externalUuid": "track-portable-lie",
              "title": "Song",
              "artist": null,
              "durationMs": null,
              "primaryLanguage": null,
              "isMixedLanguage": false,
              "sourceFingerprint": "fp",
              "createdAt": 1700000000000,
              "mediaSources": [{
                "sourceKind": "LOCAL_FILE",
                "locator": {
                  "value": "content://media/external/audio/9",
                  "locatorKind": "LOCAL_CONTENT_URI",
                  "portable": true,
                  "relinkRequired": false,
                  "note": "hand edited"
                },
                "healthState": "HEALTHY",
                "permissionState": "GRANTED_URI",
                "permissionDetail": null,
                "createdAt": 1700000000001
              }]
            }]
        """.trimIndent()

        val thrown = assertThrows(JsonException::class.java) {
            MigrationTrackExport.decodeTracks(lie)
        }
        assertTrue(
            "拒绝理由必须说明本地 locator 不得可移植：${thrown.message}",
            (thrown.message ?: "").contains("可移植"),
        )
    }

    @Test
    fun `AC1 null metadata survives a round trip`() {
        val track = sampleTrack().copy(
            title = null,
            artist = null,
            durationMs = null,
            primaryLanguage = null,
        )
        val text = MigrationTrackExport.encodeTracks(listOf(track))
        val decoded = MigrationTrackExport.decodeTracks(text).single()

        assertNull(decoded.title)
        assertNull(decoded.artist)
        assertNull(decoded.durationMs)
        assertNull(decoded.primaryLanguage)
        assertEquals(track, decoded)
        // Absent metadata is still written as an explicit null, never dropped.
        listOf("title", "artist", "durationMs", "primaryLanguage").forEach { key ->
            assertTrue("缺少显式 null 的字段 '$key'", text.contains("\"$key\":null"))
        }
    }

    @Test
    fun `remote scheme is classified as REMOTE_URI`() {
        val remote = MigrationTrackExport.exportedLocator("https://example.com/a.mp3")

        assertEquals("REMOTE_URI", remote.locatorKind)
        assertEquals(MigrationTrackExport.REMOTE_URI_KIND, remote.locatorKind)
        assertFalse(remote.portable)
        assertTrue(remote.relinkRequired)

        // The honest kind must survive a round trip instead of decaying into
        // LOCAL_PATH, and it stays non-portable even though it is remote.
        val decoded = MigrationTrackExport.decodeTracks(
            MigrationTrackExport.encodeTracks(
                listOf(
                    sampleTrack().copy(
                        mediaSources = listOf(
                            sampleTrack().mediaSources.single().copy(locator = remote),
                        ),
                    ),
                ),
            ),
        ).single()
        assertEquals("REMOTE_URI", decoded.mediaSources.single().locator.locatorKind)
        assertFalse(decoded.mediaSources.single().locator.portable)
    }

    @Test
    fun `lineOrder beyond Int range is rejected`() {
        val outOfRange = """
            [{
              "trackUuid": "$TRACK_UUID",
              "lineKey": "en|raw line|1",
              "language": "en",
              "lineOrder": 5000000000,
              "rawText": "raw line",
              "rawStartTimeMs": 0,
              "rawEndTimeMs": null,
              "rawLineNumber": 1,
              "normalizedText": "raw line",
              "startTimeMs": 0,
              "endTimeMs": 1,
              "timingSource": "RAW",
              "validityState": "VALID",
              "inlineTimingMs": null
            }]
        """.trimIndent()

        val thrown = assertThrows(JsonException::class.java) {
            MigrationTrackExport.decodeLyricLines(outOfRange)
        }
        assertTrue(
            "拒绝理由必须点名 lineOrder：${thrown.message}",
            (thrown.message ?: "").contains("lineOrder"),
        )
    }

    // -----------------------------------------------------------------
    // T16.1 contract — sections feed the Manifest without contradiction
    // -----------------------------------------------------------------

    @Test
    fun `empty library sections are rejected by the T16 1 manifest`() {
        val sections = MigrationTrackExport.sectionsOf(
            MigrationTrackExportSnapshot(tracks = emptyList(), lyricLines = emptyList()),
        )
        assertEquals("[]", sections.getValue(MigrationSections.TRACKS))
        assertEquals("[]", sections.getValue(MigrationSections.LYRIC_LINES))

        val packageValue = MigrationPackage(
            manifest = MigrationManifest(
                exportedAt = 1_700_000_000_000L,
                appVersionName = "1.0",
                appVersionCode = 1L,
                checksums = MigrationChecksums.compute(sections),
                dataSummary = MigrationDataSummary.fromSections(sections)!!,
                mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
            ),
            sections = sections,
        )
        val result = MigrationManifestCodec.encode(packageValue)
        if (result !is MigrationPackageEncode.Rejected) {
            throw AssertionError("空库必须被拒绝，实际返回 $result")
        }
        assertTrue(
            "拒绝理由必须说明包为空：${result.reason}",
            result.reason.contains("空"),
        )
    }

    @Test
    fun `a section decodes identically twice and keeps a stable checksum`() {
        val snapshot = MigrationTrackExportSnapshot(
            tracks = listOf(sampleTrack()),
            lyricLines = sampleLines(),
        )
        val first = MigrationTrackExport.sectionsOf(snapshot)
        val second = MigrationTrackExport.sectionsOf(snapshot)

        assertEquals(first.getValue(MigrationSections.TRACKS), second.getValue(MigrationSections.TRACKS))
        assertEquals(
            first.getValue(MigrationSections.LYRIC_LINES),
            second.getValue(MigrationSections.LYRIC_LINES),
        )
        assertEquals(MigrationChecksums.compute(first), MigrationChecksums.compute(second))
        // The same text must also produce the very same digest on its own.
        assertEquals(
            MigrationChecksums.sha256(first.getValue(MigrationSections.TRACKS)),
            MigrationChecksums.sha256(second.getValue(MigrationSections.TRACKS)),
        )
    }

    @Test
    fun `exported sections round trip through the T16 1 manifest checksums and counts`() {
        val snapshot = MigrationTrackExportSnapshot(
            tracks = listOf(sampleTrack()),
            lyricLines = sampleLines(),
        )
        val sections = MigrationTrackExport.sectionsOf(snapshot)
        val summary = MigrationDataSummary.fromSections(sections)!!
        assertEquals(1, summary.tracks)
        assertEquals(2, summary.lyricLines)

        val packageValue = MigrationPackage(
            manifest = MigrationManifest(
                exportedAt = 1_700_000_000_000L,
                appVersionName = "1.0",
                appVersionCode = 1L,
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary,
                mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
            ),
            sections = sections,
        )
        val text = when (val result = MigrationManifestCodec.encode(packageValue)) {
            is MigrationPackageEncode.Valid -> result.text
            is MigrationPackageEncode.Rejected -> throw AssertionError(result.reason)
        }
        val decoded = when (val result = MigrationManifestCodec.decode(text)) {
            is MigrationPackageDecode.Valid -> result.migrationPackage
            is MigrationPackageDecode.Rejected -> throw AssertionError(result.reason)
        }

        assertFalse(decoded.isEmpty())
        assertEquals(1, decoded.manifest.dataSummary.tracks)
        assertEquals(2, decoded.manifest.dataSummary.lyricLines)
        assertEquals(sections, decoded.sections)
        assertTrue(MigrationChecksums.verify(decoded.sections, decoded.manifest.checksums).isEmpty())
        assertEquals(
            snapshot.tracks,
            MigrationTrackExport.decodeTracks(decoded.sections.getValue(MigrationSections.TRACKS)),
        )
        assertEquals(
            snapshot.lyricLines,
            MigrationTrackExport.decodeLyricLines(decoded.sections.getValue(MigrationSections.LYRIC_LINES)),
        )
    }

    private companion object {
        const val TRACK_UUID = "track-stable-uuid"
        const val MEDIA_URI = "content://com.android.providers.media.documents/document/audio%3A42"

        fun sampleTrack() = ExportedTrack(
            externalUuid = TRACK_UUID,
            title = "Song A",
            artist = "Artist A",
            durationMs = 210_000L,
            primaryLanguage = "en",
            isMixedLanguage = true,
            sourceFingerprint = "fingerprint-a",
            createdAt = 1_700_000_000_000L,
            mediaSources = listOf(
                ExportedMediaSource(
                    sourceKind = "LOCAL_FILE",
                    locator = MigrationTrackExport.exportedLocator(MEDIA_URI),
                    healthState = "HEALTHY",
                    permissionState = "GRANTED_URI",
                    permissionDetail = "read=1",
                    createdAt = 1_700_000_001_000L,
                ),
            ),
        )

        fun sampleLines() = listOf(
            ExportedLyricLine(
                trackUuid = TRACK_UUID,
                lineKey = "en|raw line|1",
                language = "en",
                lineOrder = 1,
                rawText = "[00:12.00]raw line",
                rawStartTimeMs = 12_000L,
                rawEndTimeMs = 15_000L,
                rawLineNumber = 7,
                normalizedText = "raw line",
                startTimeMs = 12_500L,
                endTimeMs = 16_000L,
                timingSource = "DERIVED",
                validityState = "INVALID_TIMING",
                inlineTimingMs = "[0,120]|[1,340]",
            ),
            ExportedLyricLine(
                trackUuid = TRACK_UUID,
                lineKey = "ja|次|1",
                language = "ja",
                lineOrder = 2,
                rawText = "[00:20.00]次",
                rawStartTimeMs = 20_000L,
                rawEndTimeMs = null,
                rawLineNumber = 8,
                normalizedText = "次",
                startTimeMs = 20_000L,
                endTimeMs = 22_000L,
                timingSource = "RAW",
                validityState = "VALID",
                inlineTimingMs = null,
            ),
        )
    }
}
