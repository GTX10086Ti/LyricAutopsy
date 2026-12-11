package com.lyricautopsy.app.migration

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T17 — the preview seam: read-only, identity-preserving and explicit about media. */
class MigrationImportReaderTest {
    @Test
    fun `a verified package previews every section without touching local data`() = runBlocking {
        val verified = MigrationImportFixtures.verified()
        val local = MigrationImportLibrarySnapshot()

        val ready = MigrationImportReader.read(verified, local) as? MigrationImportRead.Ready
            ?: throw AssertionError("preview was rejected")

        assertEquals(MIGRATION_PACKAGE_FORMAT, ready.snapshot.packageValue.manifest.format)
        assertEquals(MIGRATION_PACKAGE_SCHEMA_VERSION, ready.preview.schemaVersion)
        assertEquals(MigrationImportFixtures.EXPORTED_AT, ready.preview.exportedAt)
        assertEquals(MigrationSections.ALL, ready.preview.verifiedSections.map { it.name })
        assertEquals(4, ready.preview.summary.tracks)
        assertEquals(5, ready.preview.summary.lyricLines)
        assertEquals(2, ready.preview.summary.lexemes)
        assertEquals(1, ready.preview.summary.reviewEvents)
        assertEquals(1, ready.preview.summary.grammarPacks)
        assertEquals(1, ready.preview.summary.userContent)
        // Stable identities survive byte-for-byte; no local row id is invented.
        assertEquals(
            listOf(
                MigrationImportFixtures.EN_A,
                MigrationImportFixtures.EN_B,
                MigrationImportFixtures.JA_A,
                MigrationImportFixtures.MIXED,
            ),
            ready.snapshot.tracks.map { it.externalUuid },
        )
        assertEquals(
            listOf("fp-${MigrationImportFixtures.EN_A}", "fp-${MigrationImportFixtures.EN_B}",
                "fp-${MigrationImportFixtures.JA_A}", "fp-${MigrationImportFixtures.MIXED}"),
            ready.snapshot.tracks.map { it.sourceFingerprint },
        )
        assertEquals(
            setOf(MigrationImportFixtures.EN_LEXEME, MigrationImportFixtures.JA_LEXEME),
            ready.snapshot.lexemes.map { it.externalUuid }.toSet(),
        )
        assertFalse(ready.preview.hasConflicts)
        assertFalse(ready.preview.isBlocked)
    }

    @Test
    fun `metadata-only audio is an explicit relinking state instead of an error`() = runBlocking {
        val verified = MigrationImportFixtures.verified()
        val ready = MigrationImportReader.read(verified, MigrationImportLibrarySnapshot())
            as MigrationImportRead.Ready

        assertEquals(MigrationMediaPolicy.METADATA_ONLY, ready.preview.mediaPolicy)
        assertEquals(3, ready.preview.audio.size)
        assertEquals(3, ready.preview.relinkCount)
        assertEquals(0, ready.preview.packedAudioCount)
        assertTrue(ready.preview.audio.all { it.entryName == null })
        assertTrue(ready.preview.audio.all { it.reason.orEmpty().contains("重新关联") })
        assertFalse(ready.preview.isBlocked)
    }

    @Test
    fun `included audio is shown as packed and every archive entry was verified`() = runBlocking {
        val verified = MigrationImportFixtures.verified(withPackedFiles = true)
        val ready = MigrationImportReader.read(verified, MigrationImportLibrarySnapshot())
            as MigrationImportRead.Ready

        assertEquals(2, verified.audioEntries.size)
        assertEquals(2, ready.preview.packedAudioCount)
        assertEquals(1, ready.preview.relinkCount)
        assertEquals(
            MigrationImportFixtures.AUDIO_ENTRY_EN,
            ready.preview.audio.first { it.trackUuid == MigrationImportFixtures.EN_A }.entryName,
        )
        assertTrue(
            ready.preview.audio.first { it.trackUuid == MigrationImportFixtures.MIXED }
                .reason.orEmpty().contains("重新关联"),
        )
    }

    @Test
    fun `existing UUIDs and a conflicting fingerprint become visible merge or replace conflicts`() = runBlocking {
        val verified = MigrationImportFixtures.verified()
        val local = MigrationImportLibrarySnapshot(
            trackUuids = setOf(MigrationImportFixtures.EN_A),
            trackFingerprints = mapOf(
                "fp-${MigrationImportFixtures.EN_B}" to "another-local-track",
                "fp-${MigrationImportFixtures.EN_A}" to MigrationImportFixtures.EN_A,
            ),
            lexemeUuids = setOf(MigrationImportFixtures.EN_LEXEME),
            reviewStateLexemeUuids = setOf(MigrationImportFixtures.EN_LEXEME),
            reviewEventUuids = setOf("event-en-1"),
            grammarPackTrackUuids = setOf(MigrationImportFixtures.EN_A),
            userContentLexemeUuids = setOf(MigrationImportFixtures.EN_LEXEME),
        )
        val ready = MigrationImportReader.read(verified, local) as MigrationImportRead.Ready
        val kinds = ready.preview.conflicts.map { it.kind }.toSet()

        assertTrue(kinds.contains(MigrationImportConflictKind.TRACK_UUID_EXISTS))
        assertTrue(kinds.contains(MigrationImportConflictKind.TRACK_FINGERPRINT_COLLISION))
        assertTrue(kinds.contains(MigrationImportConflictKind.LEXEME_UUID_EXISTS))
        assertTrue(kinds.contains(MigrationImportConflictKind.REVIEW_STATE_EXISTS))
        assertTrue(kinds.contains(MigrationImportConflictKind.REVIEW_EVENT_EXISTS))
        assertTrue(kinds.contains(MigrationImportConflictKind.GRAMMAR_PACK_EXISTS))
        assertTrue(kinds.contains(MigrationImportConflictKind.USER_CONTENT_EXISTS))
        // A same-UUID row is resolvable; a same-fingerprint/different-UUID row is not.
        assertFalse(ready.preview.conflicts.first {
            it.kind == MigrationImportConflictKind.TRACK_UUID_EXISTS
        }.blocking)
        assertTrue(ready.preview.conflicts.first {
            it.kind == MigrationImportConflictKind.TRACK_FINGERPRINT_COLLISION
        }.blocking)
        assertTrue(ready.preview.isBlocked)
    }

    @Test
    fun `a duplicate UUID inside the package is a blocking conflict and never collapsed`() = runBlocking {
        val verified = MigrationImportFixtures.verified(duplicateLexemeUuid = true)
        val ready = MigrationImportReader.read(verified, MigrationImportLibrarySnapshot())
            as MigrationImportRead.Ready

        val duplicates = ready.preview.conflicts.filter {
            it.kind == MigrationImportConflictKind.DUPLICATE_ID_IN_PACKAGE
        }
        assertEquals(1, duplicates.size)
        assertEquals(MigrationImportFixtures.EN_LEXEME, duplicates.first().identity)
        assertTrue(duplicates.first().blocking)
        assertTrue(ready.preview.isBlocked)
    }

    @Test
    fun `an unverifiable package never reaches the preview seam`() = runBlocking {
        val verified = MigrationImportFixtures.verified()
        val text = requireNotNull(
            (MigrationManifestCodec.encode(verified.packageValue) as? MigrationPackageEncode.Valid)?.text,
        )
        val tampered = text.replace("\\\"normalizedForm\\\":\\\"linger\\\"", "\\\"normalizedForm\\\":\\\"lingar\\\"")
        val rejection = MigrationPackageVerifier.verify(tampered) as? MigrationPackageVerification.Rejected
            ?: throw AssertionError("tampered package was accepted")
        assertTrue(rejection.reason.contains(MigrationSections.LEXEMES))
        assertNotNull(rejection.reason)
    }
}
