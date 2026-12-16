package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.OTHER_TRACK_UUID
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.OTHER_VERSION
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.TRACK_FINGERPRINT
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.TRACK_UUID
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.TRACK_VERSION
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.document
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.expectation
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.manifest
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.pack
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.packLine
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.point
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.threeLines
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonValue
import com.lyricautopsy.app.usercontent.longOrNull
import com.lyricautopsy.app.usercontent.stringOrNull
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 13 — one Grammar Pack (and its request, hidden hints and batch) is
 * bound to one lyric version.
 *
 * These are pure contract tests: no database and no device, so every rule from
 * the ticket is pinned here and the real-Room half lives in
 * `GrammarPackVersionIsolationTest` / `LyricVersionWriterTest` in androidTest.
 */
class GrammarPackVersionBindingTest {
    private val lines = threeLines()

    // ------------------------------------------------------------------
    // Request / response contracts: independent constants, versionUuid in
    // the request, prompt and pack manifest.
    // ------------------------------------------------------------------

    @Test
    fun `request and pack schema versions are independent constants`() {
        assertEquals(2, GRAMMAR_PACK_REQUEST_SCHEMA_VERSION)
        assertEquals(2, GRAMMAR_PACK_SCHEMA_VERSION)
        assertEquals(1, GRAMMAR_PACK_LEGACY_SCHEMA_VERSION)
        // Request input and pack output each have their own v2 constant; the
        // parser reads the pack constants while the request encoder reads its own.
        assertNotEquals(GRAMMAR_PACK_REQUEST_SCHEMA_VERSION, GRAMMAR_PACK_LEGACY_SCHEMA_VERSION)
        assertNotEquals(GRAMMAR_PACK_SCHEMA_VERSION, GRAMMAR_PACK_LEGACY_SCHEMA_VERSION)
    }

    @Test
    fun `request carries a nonblank version uuid in the document and prompt`() {
        val request = buildRequest(
            trackExternalUuid = TRACK_UUID,
            versionUuid = TRACK_VERSION,
            trackTitle = "Midnight Static",
            primaryLanguage = "en",
            trackFingerprint = TRACK_FINGERPRINT,
            lines = lines,
            generatedAt = 1L,
        )

        val document = Json.parse(encode(request)) as JsonValue.Obj
        assertEquals(TRACK_VERSION, document.stringOrNull("versionUuid"))
        assertEquals(GRAMMAR_PACK_REQUEST_SCHEMA_VERSION.toLong(), document.longOrNull("schemaVersion"))
        assertEquals(GRAMMAR_PACK_PROMPT_VERSION, document.stringOrNull("promptVersion"))
        // The prompt tells the model to copy versionUuid verbatim into a v2 manifest.
        assertTrue(request.prompt.contains("versionUuid"))
        assertTrue(request.prompt.contains("verbatim"))
        assertTrue(request.prompt.contains("\"schemaVersion\": $GRAMMAR_PACK_SCHEMA_VERSION"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a request never builds with an empty version uuid`() {
        buildRequest(
            trackExternalUuid = TRACK_UUID,
            versionUuid = "  ",
            trackTitle = null,
            primaryLanguage = "en",
            trackFingerprint = TRACK_FINGERPRINT,
            lines = lines,
            generatedAt = 1L,
        )
    }

    // ------------------------------------------------------------------
    // AC2: v2 manifest matching, stale targets and legacy v1 acceptance.
    // ------------------------------------------------------------------

    @Test
    fun `a v2 manifest for the confirmed version matches`() {
        assertEquals(
            GrammarPackManifestMatch.Match,
            matchManifest(manifest(), expectation()),
        )
    }

    @Test
    fun `a v2 manifest for another version rejects even with identical originals`() {
        val rejected = matchManifest(
            manifest(versionUuid = OTHER_VERSION),
            expectation(),
        ) as GrammarPackManifestMatch.Rejected

        assertEquals(GrammarPackRejection.VERSION_UUID_MISMATCH, rejected.cause)
        assertTrue(rejected.detail.contains(OTHER_VERSION))
        assertTrue(rejected.detail.contains(TRACK_VERSION))
    }

    @Test
    fun `a stale or unconfirmed target rejects every pack`() {
        val inactive = matchManifest(
            manifest(),
            expectation(targetIsActive = false),
        ) as GrammarPackManifestMatch.Rejected
        assertEquals(GrammarPackRejection.STALE_TARGET, inactive.cause)

        val unconfirmed = matchManifest(
            manifest(),
            expectation(versionUuid = "", matchingVersionUuids = emptySet()),
        ) as GrammarPackManifestMatch.Rejected
        assertEquals(GrammarPackRejection.STALE_TARGET, unconfirmed.cause)
    }

    @Test
    fun `a legacy v1 response is accepted only for one unambiguous active confirmed target`() {
        val legacyManifest = manifest(versionUuid = null)

        val accepted = matchManifest(
            legacyManifest,
            expectation(matchingVersionUuids = setOf(TRACK_VERSION)),
        )
        assertEquals(GrammarPackManifestMatch.Match, accepted)

        // Two versions with identical originals match the same fingerprint: the
        // old response cannot say which one it was for, so a fresh request is
        // required instead of silently following the active version.
        val ambiguous = matchManifest(
            legacyManifest,
            expectation(matchingVersionUuids = setOf(TRACK_VERSION, OTHER_VERSION)),
        ) as GrammarPackManifestMatch.Rejected
        assertEquals(GrammarPackRejection.LEGACY_VERSION_AMBIGUOUS, ambiguous.cause)

        // Unknown candidate set is not proof of uniqueness either.
        val unknown = matchManifest(
            legacyManifest,
            expectation(matchingVersionUuids = emptySet()),
        ) as GrammarPackManifestMatch.Rejected
        assertEquals(GrammarPackRejection.LEGACY_VERSION_AMBIGUOUS, unknown.cause)

        // A legacy response arriving after a switch to B never lands on B.
        val switched = matchManifest(
            legacyManifest,
            expectation(
                versionUuid = OTHER_VERSION,
                matchingVersionUuids = setOf(TRACK_VERSION, OTHER_VERSION),
            ),
        ) as GrammarPackManifestMatch.Rejected
        assertEquals(GrammarPackRejection.LEGACY_VERSION_AMBIGUOUS, switched.cause)
    }

    @Test
    fun `a stale target never reaches the writer`() = runBlocking {
        val writer = FakeAtomicWriter()
        val coordinator = GrammarPackImportCoordinator(
            writer = writer,
            trackId = GrammarPackContractFixtures.TRACK_ID,
            expectation = expectation(versionUuid = OTHER_VERSION, targetIsActive = false),
            currentLines = lines,
        )
        val stalePack = pack(
            packLines = listOf(packLine(lines[0])),
            versionUuid = TRACK_VERSION,
        )

        val result = coordinator.import(stalePack)

        assertTrue("expected rejection, got $result", result is GrammarPackAtomicImportResult.Rejected)
        assertEquals(0, writer.calls.size)
        assertTrue(writer.snapshot().isEmpty())
    }

    @Test
    fun `apply time target rejection is reported as rejected and writes nothing`() = runBlocking {
        val writer = object : GrammarPackAtomicWriter {
            override suspend fun write(
                trackId: Long,
                pack: GrammarPack,
                lines: List<com.lyricautopsy.app.data.GrammarLinePersistence>,
            ): Long = throw GrammarPackTargetRejectedException("目标歌词版本已切换，请重新预览后再导入")
        }
        val coordinator = GrammarPackImportCoordinator(
            writer = writer,
            trackId = GrammarPackContractFixtures.TRACK_ID,
            expectation = expectation(),
            currentLines = lines,
        )

        val result = coordinator.import(pack(packLines = listOf(packLine(lines[0]))))

        val rejected = result as GrammarPackAtomicImportResult.Rejected
        assertTrue(rejected.reason.contains("目标歌词版本已切换"))
    }

    // ------------------------------------------------------------------
    // AC1/AC2: batch identity includes the version.
    // ------------------------------------------------------------------

    @Test
    fun `merging batches for two lyric versions is rejected`() {
        val first = pack(
            packLines = listOf(packLine(lines[0])),
            versionUuid = TRACK_VERSION,
        )
        val second = pack(
            packLines = listOf(packLine(lines[1])),
            versionUuid = OTHER_VERSION,
        )

        val rejected = mergeGrammarPacks(listOf(first, second)) as GrammarPackMergeResult.Rejected

        assertTrue(rejected.reason.contains("versionUuid"))
        assertTrue(rejected.reason.contains(TRACK_VERSION))
        assertTrue(rejected.reason.contains(OTHER_VERSION))
    }

    @Test
    fun `merging batches of one version keeps that version uuid`() {
        val first = pack(packLines = listOf(packLine(lines[0])), batchIndex = 1, batchTotal = 2)
        val second = pack(packLines = listOf(packLine(lines[1])), batchIndex = 2, batchTotal = 2)

        val merged = mergeGrammarPacks(listOf(first, second)) as GrammarPackMergeResult.Merged

        assertEquals(TRACK_VERSION, merged.pack.manifest.versionUuid)
        assertEquals(2, merged.pack.lines.size)
    }

    @Test
    fun `a batch document for another version is excluded while the matching one imports`() =
        runBlocking {
            val writer = FakeAtomicWriter()
            val coordinator = GrammarPackBatchImportCoordinator(
                writer = writer,
                trackId = GrammarPackContractFixtures.TRACK_ID,
                expectation = expectation(),
                currentLines = lines,
            )
            fun documentFor(versionUuid: String, line: GrammarLine): String =
                document(
                    lines = lines,
                    packLines = listOf(line),
                    versionUuid = versionUuid,
                )

            val result = coordinator.import(
                listOf(
                    documentFor(TRACK_VERSION, packLine(lines[0])),
                    documentFor(OTHER_VERSION, packLine(lines[1])),
                ),
            )

            val imported = result as GrammarPackBatchImportResult.Imported
            assertEquals(1, writer.calls.size)
            assertEquals(listOf(lines[0].lineKey), writer.calls.single().map { it.lineKey })
            assertEquals(1, imported.skippedReasons.size)
            assertTrue(imported.skippedReasons.single().contains("另一个歌词版本"))
        }

    @Test
    fun `a pack for another song still rejects before the version check`() {
        val rejected = matchManifest(
            manifest(trackExternalUuid = OTHER_TRACK_UUID, versionUuid = OTHER_VERSION),
            expectation(),
        ) as GrammarPackManifestMatch.Rejected

        assertEquals(GrammarPackRejection.TRACK_UUID_MISMATCH, rejected.cause)
    }

    // ------------------------------------------------------------------
    // AC4: identical originals, different packs — one version's replacement
    // or a late response never changes the other version.
    // ------------------------------------------------------------------

    @Test
    fun `late response planned for version A cannot be applied to version B`() = runBlocking {
        val writer = FakeAtomicWriter()
        // A pack produced for version A while the active selection is B.
        val latePack = pack(
            packLines = listOf(packLine(lines[0], listOf(point(quote = "Hello")))),
            versionUuid = TRACK_VERSION,
        )
        val coordinator = GrammarPackImportCoordinator(
            writer = writer,
            trackId = GrammarPackContractFixtures.TRACK_ID,
            expectation = expectation(
                versionUuid = OTHER_VERSION,
                matchingVersionUuids = setOf(TRACK_VERSION, OTHER_VERSION),
            ),
            currentLines = lines,
        )

        val result = coordinator.import(latePack)

        val rejected = result as GrammarPackAtomicImportResult.Rejected
        assertTrue(rejected.reason.contains("另一个歌词版本"))
        assertEquals(0, writer.calls.size)
        assertTrue(writer.snapshot().isEmpty())
    }

    @Test
    fun `a failed batch for one version never reaches the other version's writer`() = runBlocking {
        val writer = FakeAtomicWriter()
        val coordinator = GrammarPackBatchImportCoordinator(
            writer = writer,
            trackId = GrammarPackContractFixtures.TRACK_ID,
            expectation = expectation(versionUuid = OTHER_VERSION, targetIsActive = false),
            currentLines = lines,
        )
        fun documentFor(line: GrammarLine, versionUuid: String): String =
            document(
                lines = lines,
                packLines = listOf(line),
                versionUuid = versionUuid,
            )

        val result = coordinator.import(
            listOf(
                documentFor(packLine(lines[0]), TRACK_VERSION),
                documentFor(packLine(lines[1]), OTHER_VERSION),
            ),
        )

        assertTrue("expected rejection, got $result", result is GrammarPackBatchImportResult.Rejected)
        assertEquals(0, writer.calls.size)
        assertTrue(writer.snapshot().isEmpty())
    }

    @Test
    fun `lyrics fingerprint ignores timestamps so identical originals share it`() {
        val original = pack(packLines = listOf(packLine(lines[0])))
        val retimedLines = lines.map { it.copy(startTimeMs = it.startTimeMs + 500L) }
        val retimed = pack(packLines = listOf(packLine(lines[0])), lines = retimedLines)

        assertEquals(original.manifest.lyricsFingerprint, retimed.manifest.lyricsFingerprint)
        assertTrue(GRAMMAR_PACK_PROMPT_VERSION.contains("v3"))
    }
}
