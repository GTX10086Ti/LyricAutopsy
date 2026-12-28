package com.lyricautopsy.app.migration

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 17 — pure merge/conflict contract shared by the preview reader and the
 * import transaction.
 */
class MigrationImportMergeContractTest {
    @Test
    fun `foreign version owner blocks both modes in the preview`() = runBlocking {
        val base = fixtureSnapshot()
        val local = MigrationImportLibrarySnapshot(
            lyricVersions = mapOf(
                MigrationImportFixtures.EN_A to versionContentOf(base, MigrationImportFixtures.EN_A)
                    .copy(trackUuid = "other-local-song"),
            ),
        )
        val conflict = MigrationImportMerge.conflicts(base, local)
            .single { it.kind == MigrationImportConflictKind.LYRIC_VERSION_FOREIGN_OWNER }
        assertTrue(conflict.blocking)
        assertTrue(conflict.detail.contains("other-local-song"))

        val ready = MigrationImportReader.read(MigrationImportFixtures.verified(), local)
            as MigrationImportRead.Ready
        assertTrue(ready.preview.isBlocked)
        assertTrue(
            ready.preview.conflicts.any {
                it.kind == MigrationImportConflictKind.LYRIC_VERSION_FOREIGN_OWNER && it.blocking
            },
        )
    }

    @Test
    fun `identical shared version UUID is non-blocking and needs no fingerprint`() = runBlocking {
        val base = fixtureSnapshot()
        val local = MigrationImportLibrarySnapshot(
            lyricVersions = mapOf(
                MigrationImportFixtures.EN_A to versionContentOf(base, MigrationImportFixtures.EN_A),
            ),
        )
        val conflicts = MigrationImportMerge.conflicts(base, local)
        val exists = conflicts.single { it.kind == MigrationImportConflictKind.LYRIC_VERSION_EXISTS }
        assertFalse(exists.blocking)
        assertTrue(conflicts.none { it.blocking })

        val ready = MigrationImportReader.read(MigrationImportFixtures.verified(), local)
            as MigrationImportRead.Ready
        assertFalse(ready.preview.isBlocked)
        assertTrue(
            ready.preview.conflicts.any {
                it.kind == MigrationImportConflictKind.LYRIC_VERSION_EXISTS && !it.blocking
            },
        )
    }

    @Test
    fun `altered immutable content under a shared UUID compares directly without fingerprints`() = runBlocking {
        val base = fixtureSnapshot()
        val localContent = versionContentOf(base, MigrationImportFixtures.EN_A)
        assertNull(localContent.contentFingerprint)
        val local = MigrationImportLibrarySnapshot(
            lyricVersions = mapOf(
                MigrationImportFixtures.EN_A to localContent.copy(
                    lines = localContent.lines.map { it.copy(normalizedText = "altered lyric") },
                ),
            ),
        )
        val conflict = MigrationImportMerge.conflicts(base, local)
            .single { it.kind == MigrationImportConflictKind.LYRIC_VERSION_CONTENT_CONFLICT }
        assertTrue(conflict.blocking)
        assertEquals(MigrationImportFixtures.EN_A, conflict.identity)
    }

    @Test
    fun `differing content fingerprints for the same version UUID block`() = runBlocking {
        val base = fixtureSnapshot()
        val packageVersion = base.lyricVersions.single {
            it.versionUuid == MigrationImportFixtures.EN_A
        }.copy(contentFingerprint = "pkg-fp")
        val snapshot = base.copy(
            lyricVersions = base.lyricVersions.map {
                if (it.versionUuid == MigrationImportFixtures.EN_A) packageVersion else it
            },
        )
        val local = MigrationImportLibrarySnapshot(
            lyricVersions = mapOf(
                MigrationImportFixtures.EN_A to versionContentOf(base, MigrationImportFixtures.EN_A)
                    .copy(contentFingerprint = "local-fp"),
            ),
        )
        val conflict = MigrationImportMerge.conflicts(snapshot, local)
            .single { it.kind == MigrationImportConflictKind.LYRIC_VERSION_CONTENT_CONFLICT }
        assertTrue(conflict.blocking)
        assertTrue(conflict.detail.contains("contentFingerprint"))
    }

    @Test
    fun `equal fingerprint with different stored content is a blocking collision`() = runBlocking {
        val base = fixtureSnapshot()
        val packageVersion = base.lyricVersions.single {
            it.versionUuid == MigrationImportFixtures.EN_A
        }.copy(contentFingerprint = "shared-fp")
        val snapshot = base.copy(
            lyricVersions = base.lyricVersions.map {
                if (it.versionUuid == MigrationImportFixtures.EN_A) packageVersion else it
            },
        )
        val localContent = versionContentOf(base, MigrationImportFixtures.EN_A)
        val local = MigrationImportLibrarySnapshot(
            lyricVersions = mapOf(
                MigrationImportFixtures.EN_A to localContent.copy(
                    contentFingerprint = "shared-fp",
                    lines = localContent.lines.map { it.copy(normalizedText = "different") },
                ),
            ),
        )
        val conflict = MigrationImportMerge.conflicts(snapshot, local)
            .single { it.kind == MigrationImportConflictKind.LYRIC_VERSION_FINGERPRINT_COLLISION }
        assertTrue(conflict.blocking)
    }

    @Test
    fun `distinct version UUIDs with equal digests are not collapsed`() = runBlocking {
        val base = fixtureSnapshot()
        val snapshot = base.copy(
            lyricVersions = base.lyricVersions.map { it.copy(contentFingerprint = "same-digest") },
        )
        val local = MigrationImportLibrarySnapshot(
            lyricVersions = mapOf(
                "local-other-version" to versionContentOf(base, MigrationImportFixtures.EN_A)
                    .copy(contentFingerprint = "same-digest"),
            ),
        )
        val versionConflicts = MigrationImportMerge.conflicts(snapshot, local)
            .filter {
                it.kind == MigrationImportConflictKind.LYRIC_VERSION_EXISTS ||
                    it.kind == MigrationImportConflictKind.LYRIC_VERSION_CONTENT_CONFLICT ||
                    it.kind == MigrationImportConflictKind.LYRIC_VERSION_FINGERPRINT_COLLISION ||
                    it.kind == MigrationImportConflictKind.LYRIC_VERSION_FOREIGN_OWNER
            }
        assertTrue("distinct UUIDs must stay distinct: $versionConflicts", versionConflicts.isEmpty())
    }

    @Test
    fun `an unmaterialized legacy shell may receive imported lines once`() = runBlocking {
        val base = fixtureSnapshot()
        val local = MigrationImportLibrarySnapshot(
            lyricVersions = mapOf(
                MigrationImportFixtures.EN_A to LocalLyricVersionContent(
                    trackUuid = MigrationImportFixtures.EN_A,
                    splitRule = "LEGACY",
                ),
            ),
        )
        val conflicts = MigrationImportMerge.conflicts(base, local)
        assertTrue(conflicts.none { it.blocking })
        assertTrue(conflicts.any { it.kind == MigrationImportConflictKind.LYRIC_VERSION_EXISTS })
    }

    @Test
    fun `conflicting clip UUID blocks while an identical clip is non-blocking`() = runBlocking {
        val clip = sampleClip()
        val base = fixtureSnapshot().copy(practiceClips = listOf(clip))

        val differing = MigrationImportLibrarySnapshot(
            practiceClipContents = mapOf(clip.externalUuid to clip.copy(endMs = clip.endMs + 1L)),
        )
        val conflict = MigrationImportMerge.conflicts(base, differing)
            .single { it.kind == MigrationImportConflictKind.PRACTICE_CLIP_CONTENT_CONFLICT }
        assertTrue(conflict.blocking)

        val identical = MigrationImportLibrarySnapshot(
            practiceClipContents = mapOf(clip.externalUuid to clip),
        )
        val exists = MigrationImportMerge.conflicts(base, identical)
            .single { it.kind == MigrationImportConflictKind.PRACTICE_CLIP_EXISTS }
        assertFalse(exists.blocking)

        val uuidsOnly = MigrationImportLibrarySnapshot(
            practiceClipUuids = setOf(clip.externalUuid),
        )
        assertFalse(
            MigrationImportMerge.conflicts(base, uuidsOnly).any { it.blocking },
        )
    }

    @Test
    fun `lexeme identity conflict blocks while a matching identity is non-blocking`() = runBlocking {
        val base = fixtureSnapshot()
        val conflictLocal = MigrationImportLibrarySnapshot(
            lexemeUuids = setOf(MigrationImportFixtures.EN_LEXEME),
            lexemeIdentities = mapOf(
                MigrationImportFixtures.EN_LEXEME to MigrationLexemeIdentity("ja", "のこる"),
            ),
        )
        val conflict = MigrationImportMerge.conflicts(base, conflictLocal)
            .single { it.kind == MigrationImportConflictKind.LEXEME_IDENTITY_CONFLICT }
        assertTrue(conflict.blocking)

        val matchingLocal = MigrationImportLibrarySnapshot(
            lexemeUuids = setOf(MigrationImportFixtures.EN_LEXEME),
            lexemeIdentities = mapOf(
                MigrationImportFixtures.EN_LEXEME to MigrationLexemeIdentity("en", "linger"),
            ),
        )
        val exists = MigrationImportMerge.conflicts(base, matchingLocal)
            .single { it.kind == MigrationImportConflictKind.LEXEME_UUID_EXISTS }
        assertFalse(exists.blocking)
    }

    @Test
    fun `broken live clip pointer is rejected before preview`() = runBlocking {
        val base = MigrationImportFixtures.verified().packageValue
        val broken = sampleClip().copy(
            status = MigrationPracticeClipExport.STATUS_ATTACHED,
            liveLineVersionUuid = MigrationImportFixtures.EN_A,
            liveLexemeUuid = MigrationImportFixtures.EN_LEXEME,
            liveOccurrenceStart = 999,
        )
        val sections = LinkedHashMap(base.sections).apply {
            put(
                MigrationSections.PRACTICE_CLIPS,
                MigrationPracticeClipExport.encodePracticeClips(listOf(broken)),
            )
        }
        val summary = MigrationDataSummary.fromSections(sections)!!
        val rebuilt = MigrationPackage(
            manifest = base.manifest.copy(
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary,
            ),
            sections = sections,
        )
        val verified = MigrationPackageVerifier.verify(rebuilt)
            as MigrationPackageVerification.Verified
        val result = MigrationImportReader.read(verified, MigrationImportLibrarySnapshot())
        assertTrue(result is MigrationImportRead.Rejected)
        assertTrue((result as MigrationImportRead.Rejected).reason.contains("999"))
    }

    @Test
    fun `blocking rejection names the conflict detail`() = runBlocking {
        val base = fixtureSnapshot()
        val local = MigrationImportLibrarySnapshot(
            lyricVersions = mapOf(
                MigrationImportFixtures.EN_A to versionContentOf(base, MigrationImportFixtures.EN_A)
                    .copy(trackUuid = "foreign-owner"),
            ),
        )
        val reason = MigrationImportMerge.blockingRejection(base, local)
        assertNotNull(reason)
        assertTrue(reason.orEmpty().contains("foreign-owner"))
        assertTrue(reason.orEmpty().contains(MigrationImportFixtures.EN_A))
    }

    @Test
    fun `local legacy same-range collision is reported and never collapsed`() = runBlocking {
        val base = fixtureSnapshot()
        val occurrence = base.occurrences.first()
        val position = OccurrencePosition(
            trackUuid = occurrence.trackUuid,
            versionUuid = occurrence.versionUuid,
            lineKey = occurrence.lineKey,
            utf16Start = occurrence.utf16Start,
            utf16End = occurrence.utf16End,
        )

        val sameLexemeLocal = MigrationImportLibrarySnapshot(
            occurrencePositions = mapOf(position to setOf(occurrence.lexemeUuid, "legacy-peer")),
            occurrenceCollisionPositions = setOf(position),
        )
        val preserved = MigrationImportMerge.conflicts(base, sameLexemeLocal)
            .single { it.kind == MigrationImportConflictKind.OCCURRENCE_RANGE_COLLISION }
        assertFalse(preserved.blocking)
        assertTrue(preserved.detail.contains("旧版重复"))

        val otherLexemeLocal = MigrationImportLibrarySnapshot(
            occurrencePositions = mapOf(position to setOf("legacy-peer")),
            occurrenceCollisionPositions = setOf(position),
        )
        val blocked = MigrationImportMerge.conflicts(base, otherLexemeLocal)
            .single { it.kind == MigrationImportConflictKind.OCCURRENCE_RANGE_COLLISION }
        assertTrue(blocked.blocking)
    }

    @Test
    fun `different lexeme at an occupied local position previews both choices and defaults to local`() =
        runBlocking {
            val base = fixtureSnapshot()
            val occurrence = base.occurrences.first()
            val position = OccurrencePosition(
                trackUuid = occurrence.trackUuid,
                versionUuid = occurrence.versionUuid,
                lineKey = occurrence.lineKey,
                utf16Start = occurrence.utf16Start,
                utf16End = occurrence.utf16End,
            )
            val local = MigrationImportLibrarySnapshot(
                occurrencePositions = mapOf(position to setOf("lexeme-other")),
                occurrenceManualAssignments = mapOf(position to true),
                lexemeIdentities = mapOf(
                    "lexeme-other" to MigrationLexemeIdentity("en", "lingered"),
                ),
            )
            val ready = MigrationImportReader.read(MigrationImportFixtures.verified(), local)
                as MigrationImportRead.Ready
            assertFalse(ready.preview.isBlocked)
            val assignment = ready.preview.occurrenceAssignments.single()
            assertEquals(position, assignment.position)
            assertEquals("lexeme-other", assignment.localLexemeUuid)
            assertEquals(occurrence.lexemeUuid, assignment.backupLexemeUuid)
            assertTrue(assignment.localManuallyAssigned)
            assertEquals(
                MigrationOccurrenceChoice.KEEP_LOCAL,
                assignment.defaultChoice,
            )
            val conflict = ready.preview.conflicts
                .single { it.kind == MigrationImportConflictKind.OCCURRENCE_ASSIGNMENT_CONFLICT }
            assertFalse(conflict.blocking)
            // Both choices are named, the local one first.
            assertTrue(conflict.detail, conflict.detail.contains("保留本机关联"))
            assertTrue(conflict.detail, conflict.detail.contains("改用备份关联"))
            assertTrue(conflict.detail, conflict.detail.contains("lingered"))
            // An ordinary conflict never borrows the legacy exception.
            assertTrue(
                ready.preview.conflicts.none {
                    it.kind == MigrationImportConflictKind.OCCURRENCE_RANGE_COLLISION
                },
            )
            assertNull(MigrationImportMerge.blockingRejection(base, local))
        }

    @Test
    fun `legacy collision position is reported but never offered as an ordinary choice`() = runBlocking {
        val base = fixtureSnapshot()
        val occurrence = base.occurrences.first()
        val position = OccurrencePosition(
            trackUuid = occurrence.trackUuid,
            versionUuid = occurrence.versionUuid,
            lineKey = occurrence.lineKey,
            utf16Start = occurrence.utf16Start,
            utf16End = occurrence.utf16End,
        )
        val local = MigrationImportLibrarySnapshot(
            occurrencePositions = mapOf(position to setOf("legacy-peer", "legacy-peer-2")),
            occurrenceCollisionPositions = setOf(position),
            occurrenceManualAssignments = mapOf(position to true),
        )
        val ready = MigrationImportReader.read(MigrationImportFixtures.verified(), local)
            as MigrationImportRead.Ready
        assertTrue(ready.preview.occurrenceAssignments.isEmpty())
        assertTrue(
            ready.preview.conflicts.any {
                it.kind == MigrationImportConflictKind.OCCURRENCE_RANGE_COLLISION
            },
        )
        assertTrue(
            ready.preview.conflicts.none {
                it.kind == MigrationImportConflictKind.OCCURRENCE_ASSIGNMENT_CONFLICT
            },
        )
    }

    @Test
    fun `clip at a conflicting position is reconciled before its contents are compared`() =
        runBlocking {
            val occurrence = fixtureSnapshot().occurrences.first()
            val attached = sampleClip().copy(
                status = MigrationPracticeClipExport.STATUS_ATTACHED,
                liveLineVersionUuid = MigrationImportFixtures.EN_A,
                liveLexemeUuid = MigrationImportFixtures.EN_LEXEME,
                liveOccurrenceStart = occurrence.utf16Start,
            )
            val base = fixtureSnapshot().copy(practiceClips = listOf(attached))
            val position = OccurrencePosition(
                trackUuid = occurrence.trackUuid,
                versionUuid = occurrence.versionUuid,
                lineKey = occurrence.lineKey,
                utf16Start = occurrence.utf16Start,
                utf16End = occurrence.utf16End,
            )
            val local = MigrationImportLibrarySnapshot(
                practiceClipContents = mapOf(
                    attached.externalUuid to attached.copy(liveLexemeUuid = "lexeme-reassigned"),
                ),
                occurrencePositions = mapOf(position to setOf("lexeme-reassigned")),
                occurrenceManualAssignments = mapOf(position to true),
            )
            val ready = MigrationImportReader.read(MigrationImportFixtures.verified(), local)
                as MigrationImportRead.Ready
            val conflicts = MigrationImportMerge.conflicts(base, local)
            assertFalse(ready.preview.isBlocked)
            assertTrue(
                "reader must expose the same conflict",
                ready.preview.conflicts.any {
                    it.kind == MigrationImportConflictKind.OCCURRENCE_ASSIGNMENT_CONFLICT
                },
            )
            assertTrue(MigrationImportMerge.occurrenceAssignments(base, local).isNotEmpty())
            // The surviving occurrence keeps one link, so the clip is an existing
            // record rather than "content changed" or "live link silently moved".
            assertTrue(
                conflicts.any {
                    it.kind == MigrationImportConflictKind.PRACTICE_CLIP_EXISTS && !it.blocking
                },
            )
            assertTrue(
                conflicts.none {
                    it.kind == MigrationImportConflictKind.PRACTICE_CLIP_CONTENT_CONFLICT
                },
            )
            assertTrue(
                conflicts.none {
                    it.kind == MigrationImportConflictKind.PRACTICE_CLIP_LIVE_LINK_CHANGED
                },
            )
            assertTrue(
                conflicts.any {
                    it.kind == MigrationImportConflictKind.OCCURRENCE_ASSIGNMENT_CONFLICT
                },
            )

            // A genuinely edited clip range is still a blocking content conflict.
            val edited = local.copy(
                practiceClipContents = mapOf(
                    attached.externalUuid to attached.copy(
                        liveLexemeUuid = "lexeme-reassigned",
                        endMs = attached.endMs + 1L,
                    ),
                ),
            )
            assertTrue(
                MigrationImportMerge.conflicts(base, edited).any {
                    it.kind == MigrationImportConflictKind.PRACTICE_CLIP_CONTENT_CONFLICT && it.blocking
                },
            )
        }

    @Test
    fun `changed live clip link is reconciled separately from clip content`() = runBlocking {
        val attached = sampleClip().copy(
            status = MigrationPracticeClipExport.STATUS_ATTACHED,
            liveLineVersionUuid = MigrationImportFixtures.EN_A,
            liveLexemeUuid = MigrationImportFixtures.EN_LEXEME,
            liveOccurrenceStart = 24,
        )
        val base = fixtureSnapshot().copy(practiceClips = listOf(attached))
        val local = MigrationImportLibrarySnapshot(
            practiceClipContents = mapOf(
                attached.externalUuid to attached.copy(liveLexemeUuid = "lexeme-reassigned"),
            ),
        )
        val conflicts = MigrationImportMerge.conflicts(base, local)
        val linkChanged = conflicts.single {
            it.kind == MigrationImportConflictKind.PRACTICE_CLIP_LIVE_LINK_CHANGED
        }
        assertFalse(linkChanged.blocking)
        assertTrue(conflicts.none { it.kind == MigrationImportConflictKind.PRACTICE_CLIP_CONTENT_CONFLICT })

        val changedContent = local.copy(
            practiceClipContents = mapOf(
                attached.externalUuid to attached.copy(
                    liveLexemeUuid = "lexeme-reassigned",
                    endMs = attached.endMs + 1L,
                ),
            ),
        )
        assertTrue(
            MigrationImportMerge.conflicts(base, changedContent).any {
                it.kind == MigrationImportConflictKind.PRACTICE_CLIP_CONTENT_CONFLICT && it.blocking
            },
        )
    }

    private suspend fun fixtureSnapshot(): MigrationImportSnapshot =
        (MigrationImportReader.read(
            MigrationImportFixtures.verified(),
            MigrationImportLibrarySnapshot(),
        ) as MigrationImportRead.Ready).snapshot

    private fun versionContentOf(
        snapshot: MigrationImportSnapshot,
        versionUuid: String,
    ): LocalLyricVersionContent {
        val version = snapshot.lyricVersions.single { it.versionUuid == versionUuid }
        return MigrationImportMerge.localContentOf(
            version,
            snapshot.lyricLines.filter { it.versionUuid == versionUuid },
        )
    }

    private fun sampleClip() = ExportedPracticeClip(
        externalUuid = "clip-merge",
        trackUuid = MigrationImportFixtures.EN_A,
        sourceVersionUuid = MigrationImportFixtures.EN_A,
        lineKey = MigrationImportFixtures.EN_LINE,
        lineOrder = 1,
        contextText = "Every memory seems to linger",
        utf16Start = 2,
        utf16End = 10,
        selectedText = "memory",
        name = "clip",
        source = "歌曲精听",
        estimated = false,
        startMs = 1_000L,
        endMs = 2_000L,
        createdAt = MigrationImportFixtures.CREATED_AT,
        status = MigrationPracticeClipExport.STATUS_DETACHED,
    )
}
