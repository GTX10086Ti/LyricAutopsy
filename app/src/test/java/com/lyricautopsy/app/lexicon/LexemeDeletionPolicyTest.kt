package com.lyricautopsy.app.lexicon

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Ticket 09 · Stories 32, 34–36 · Checks 23, 39.
 *
 * Pure rules behind safe learner-created lexeme deletion: successor
 * requirement, request validation (including "selecting a successor alone
 * moves no links"), deterministic impact signature used to invalidate a stale
 * preview, and safe managed-file path resolution.
 */
class LexemeDeletionPolicyTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun peer(
        id: Long,
        reading: String,
        meaning: String = "释义$id",
        isDefault: Boolean = false,
    ) = ReassignmentPeer(
        lexemeId = id,
        externalUuid = "uuid-$id",
        displayForm = "生",
        normalizedForm = "生",
        language = "ja",
        reading = reading,
        ipa = null,
        meaning = meaning,
        learnerCreated = id != 9L,
        isRecognitionDefault = isDefault,
    )

    private fun basePreview(): LexemeDeletionPreview = LexemeDeletionPreview(
        lexemeId = 1L,
        externalUuid = "uuid-1",
        language = "ja",
        normalizedForm = "生",
        displayForm = "生",
        partOfSpeech = "名词",
        reading = "なま",
        ipa = null,
        meaning = "生的",
        recallCue = "食物",
        learnerCreated = true,
        isRecognitionDefault = true,
        currentDefaultExternalUuid = "uuid-1",
        peers = listOf(peer(2L, "せい")),
        requiresSuccessor = true,
        occurrences = listOf(
            DeletionOccurrenceImpact(
                occurrenceId = 10L,
                lexemeId = 1L,
                lyricLineId = 100L,
                trackId = 500L,
                songTitle = "夕暮れの駅",
                versionUuid = "v-active",
                versionDisplayName = "主歌词",
                versionActive = true,
                lineKey = "ja|生の音|1",
                lineOrder = 1,
                lineText = "生の音",
                translationText = "生命的声音",
                lineStartMs = 1_000L,
                lineEndMs = 3_000L,
                utf16Start = 0,
                utf16End = 1,
                surface = "生",
                language = "ja",
                manuallyAssigned = false,
                legacySpanSlot = 0L,
                contextualMeaning = "生的",
                provenance = "DICTIONARY",
                clipIds = listOf(30L),
            ),
        ),
        affectedSongs = listOf(
            DeletionSongImpact(
                trackId = 500L,
                songTitle = "夕暮れの駅",
                occurrenceCount = 1,
                activeOccurrenceCount = 1,
                inactiveOccurrenceCount = 0,
                versionLabels = listOf("当前版本 · 主歌词"),
            ),
        ),
        clips = listOf(
            DeletionClipImpact(
                clipId = 30L,
                externalUuid = "clip-uuid",
                name = "第一处 生",
                occurrenceId = 10L,
                trackId = 500L,
                lineKey = "ja|生の音|1",
                contextText = "生の音",
                selectedText = "生",
                startMs = 1_200L,
                endMs = 2_400L,
                source = "歌曲精听",
            ),
        ),
        activeOccurrenceCount = 1,
        inactiveOccurrenceCount = 0,
        personal = DeletionPersonalImpact(
            note = "笔记",
            familiarity = "LEARNING",
            hidden = false,
            tags = listOf("jlpt"),
            corrections = listOf(DeletionCorrectionImpact("MEANING", "纠正")),
            studyPreference = "FORCE",
            pronunciationFlagged = true,
            readingNote = "nama",
            pendingRequestCount = 1,
        ),
        history = DeletionHistoryImpact(
            reviewEventCount = 2,
            ratingSummary = listOf("KNOW×2"),
            state = DeletionReviewStateImpact(
                lastRating = "KNOW",
                reviewCount = 2,
                lastReviewedAt = 5_000L,
                dueAt = 86_405_000L,
            ),
        ),
        pronunciationTargetExists = true,
        audio = listOf(
            DeletionAudioImpact(
                recordingUuid = "rec-1",
                label = "我的录音",
                kind = "PERSONAL",
                customLabel = "慢速",
                durationMs = 600L,
                packUuid = null,
                packDisplayName = null,
                relativePath = "personal/rec-1.mp3",
                preferred = true,
                sharedWithOtherTargets = false,
                reclaimsPersonalRecording = true,
            ),
        ),
        impactSignature = "",
    ).let { it.copy(impactSignature = LexemeDeletionPolicy.signatureOf(it)) }

    @Test
    fun successorIsRequiredOnlyForADeletedDefaultWithSurvivors() {
        assertTrue(LexemeDeletionPolicy.requiresSuccessor(isRecognitionDefault = true, survivorCount = 1))
        assertTrue(LexemeDeletionPolicy.requiresSuccessor(isRecognitionDefault = true, survivorCount = 3))
        assertEquals(false, LexemeDeletionPolicy.requiresSuccessor(isRecognitionDefault = true, survivorCount = 0))
        assertEquals(false, LexemeDeletionPolicy.requiresSuccessor(isRecognitionDefault = false, survivorCount = 2))
        assertEquals(false, LexemeDeletionPolicy.requiresSuccessor(isRecognitionDefault = false, survivorCount = 0))
    }

    @Test
    fun validationRequiresSuccessorAndSeparatesItFromLinkDisposition() {
        val preview = basePreview()
        assertEquals(
            LexemeDeletionPolicy.RequestValidation.Invalid("删除默认匹配词条前必须选择同名词条继任者。"),
            LexemeDeletionPolicy.validateRequest(
                preview,
                LexemeDeletionLinkPlan.UnlinkAll,
                successorLexemeId = null,
            ),
        )
        assertTrue(
            LexemeDeletionPolicy.validateRequest(
                preview,
                LexemeDeletionLinkPlan.UnlinkAll,
                successorLexemeId = 999L,
            ) is LexemeDeletionPolicy.RequestValidation.Invalid,
        )
        assertTrue(
            LexemeDeletionPolicy.validateRequest(
                preview,
                LexemeDeletionLinkPlan.UnlinkAll,
                successorLexemeId = 1L,
            ) is LexemeDeletionPolicy.RequestValidation.Invalid,
        )
        // Choosing a successor alone (unlink all) is valid and plans no reassignment.
        assertEquals(
            LexemeDeletionPolicy.RequestValidation.Valid,
            LexemeDeletionPolicy.validateRequest(
                preview,
                LexemeDeletionLinkPlan.UnlinkAll,
                successorLexemeId = 2L,
            ),
        )
        assertEquals(
            LexemeDeletionPolicy.RequestValidation.Valid,
            LexemeDeletionPolicy.validateRequest(
                preview,
                LexemeDeletionLinkPlan.ReassignAll(2L),
                successorLexemeId = 2L,
            ),
        )
        // Reassignment target must be another survivor in the same group.
        assertTrue(
            LexemeDeletionPolicy.validateRequest(
                preview,
                LexemeDeletionLinkPlan.ReassignAll(1L),
                successorLexemeId = 2L,
            ) is LexemeDeletionPolicy.RequestValidation.Invalid,
        )
        assertTrue(
            LexemeDeletionPolicy.validateRequest(
                preview,
                LexemeDeletionLinkPlan.ReassignAll(999L),
                successorLexemeId = 2L,
            ) is LexemeDeletionPolicy.RequestValidation.Invalid,
        )
    }

    @Test
    fun validationAllowsUnlinkOrReassignForNonDefaultAndRejectsNeedlessSuccessor() {
        val nonDefault = basePreview().copy(
            isRecognitionDefault = false,
            peers = listOf(peer(2L, "せい", isDefault = true)),
            requiresSuccessor = false,
        ).let { it.copy(impactSignature = LexemeDeletionPolicy.signatureOf(it)) }
        assertEquals(
            LexemeDeletionPolicy.RequestValidation.Valid,
            LexemeDeletionPolicy.validateRequest(nonDefault, LexemeDeletionLinkPlan.UnlinkAll, null),
        )
        assertEquals(
            LexemeDeletionPolicy.RequestValidation.Valid,
            LexemeDeletionPolicy.validateRequest(nonDefault, LexemeDeletionLinkPlan.ReassignAll(2L), null),
        )
        assertTrue(
            LexemeDeletionPolicy.validateRequest(nonDefault, LexemeDeletionLinkPlan.UnlinkAll, 2L)
                is LexemeDeletionPolicy.RequestValidation.Invalid,
        )
    }

    @Test
    fun validationForLexemeWithoutOccurrencesRequiresUnlinkPlan() {
        val noOccurrences = basePreview().copy(
            occurrences = emptyList(),
            affectedSongs = emptyList(),
            clips = emptyList(),
            activeOccurrenceCount = 0,
            inactiveOccurrenceCount = 0,
        ).let { it.copy(impactSignature = LexemeDeletionPolicy.signatureOf(it)) }
        assertEquals(
            LexemeDeletionPolicy.RequestValidation.Valid,
            LexemeDeletionPolicy.validateRequest(noOccurrences, LexemeDeletionLinkPlan.UnlinkAll, 2L),
        )
        assertTrue(
            LexemeDeletionPolicy.validateRequest(
                noOccurrences,
                LexemeDeletionLinkPlan.ReassignAll(2L),
                2L,
            ) is LexemeDeletionPolicy.RequestValidation.Invalid,
        )
    }

    @Test
    fun impactSignatureIsStableForIdenticalPreviewAndChangesWithAnyImpact() {
        val preview = basePreview()
        assertEquals(preview.impactSignature, LexemeDeletionPolicy.signatureOf(preview))
        assertTrue(preview.impactSignature.isNotEmpty())
        val variants = listOf(
            preview.copy(occurrences = preview.occurrences.map { it.copy(utf16End = 2) }),
            preview.copy(occurrences = preview.occurrences.map { it.copy(versionActive = false) }),
            preview.copy(occurrences = preview.occurrences.map { it.copy(lineText = "生の音よ") }),
            preview.copy(occurrences = preview.occurrences.map { it.copy(translationText = "改译") }),
            preview.copy(occurrences = preview.occurrences.map { it.copy(clipIds = emptyList()) }),
            preview.copy(clips = emptyList()),
            preview.copy(personal = preview.personal.copy(note = "新笔记")),
            preview.copy(personal = preview.personal.copy(tags = listOf("n5"))),
            preview.copy(personal = preview.personal.copy(pendingRequestCount = 2)),
            preview.copy(history = preview.history.copy(reviewEventCount = 3)),
            preview.copy(audio = preview.audio.map { it.copy(sharedWithOtherTargets = true, reclaimsPersonalRecording = false) }),
            preview.copy(peers = emptyList(), requiresSuccessor = false),
            preview.copy(isRecognitionDefault = false, requiresSuccessor = false),
        )
        variants.forEachIndexed { index, variant ->
            val normalized = variant.copy(impactSignature = "")
            assertNotEquals(
                "variant $index must invalidate the preview",
                preview.impactSignature,
                LexemeDeletionPolicy.signatureOf(normalized),
            )
        }
    }

    @Test
    fun managedFilesResolveOnlyInsideThePronunciationRoot() {
        val root = temporaryFolder.newFolder("pronunciation")
        val managed = File(root, "personal/rec-1.mp3")
        managed.parentFile?.mkdirs()
        managed.writeBytes(byteArrayOf(1, 2, 3))
        val safe = LexemeDeletionPolicy.resolveManagedFile(root, "personal/rec-1.mp3")
        assertEquals(File(root, "personal/rec-1.mp3").canonicalFile, safe)
        assertNull(LexemeDeletionPolicy.resolveManagedFile(root, null))
        assertNull(LexemeDeletionPolicy.resolveManagedFile(root, "  "))
        assertNull(LexemeDeletionPolicy.resolveManagedFile(root, "../escape.mp3"))
        assertNull(LexemeDeletionPolicy.resolveManagedFile(root, "personal/../../escape.mp3"))
        assertNull(LexemeDeletionPolicy.resolveManagedFile(root, "/tmp/escape.mp3"))
        assertNull(LexemeDeletionPolicy.resolveManagedFile(root, "."))
        assertNull(LexemeDeletionPolicy.resolveManagedFile(root, "personal"))
    }
}
