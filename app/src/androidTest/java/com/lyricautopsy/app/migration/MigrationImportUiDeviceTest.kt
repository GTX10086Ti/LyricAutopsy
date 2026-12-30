package com.lyricautopsy.app.migration

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.InputStream

/** T17 — Compose contract: conflicts and relinking are visible before either write choice. */
@RunWith(AndroidJUnit4::class)
class MigrationImportUiDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun previewShowsConflictsAndRelinkStateBeforeMergeOrReplace() {
        val controller = FakeController()
        var requested = 0
        composeRule.setContent {
            MaterialTheme {
                MigrationImportControls(
                    controller = controller,
                    onRequestDocument = { handOff ->
                        requested++
                        handOff { ByteArrayInputStream(ByteArray(0)) }
                    },
                )
            }
        }
        composeRule.onNodeWithTag("migration_import_toggle").performClick()
        composeRule.onNodeWithTag("migration_import_choose").performClick()
        assertEquals(1, requested)
        assertTrue(controller.prepared)

        controller.emit(
            MigrationImportUiState(
                phase = MigrationImportPhase.READY,
                preview = preview(
                    conflicts = listOf(
                        MigrationImportConflict(
                            MigrationImportConflictKind.TRACK_UUID_EXISTS,
                            "track-a",
                            "歌曲 UUID 已在本机存在",
                        ),
                        MigrationImportConflict(
                            MigrationImportConflictKind.RECOGNITION_DEFAULT_CONFLICT,
                            "peer-a",
                            "备份词条声明为识别默认，本机已有默认词条",
                        ),
                    ),
                ),
            ),
        )
        composeRule.onNodeWithTag("migration_import_song_count")
            .assertIsDisplayed().assertTextContains("歌曲 2", substring = true)
        composeRule.onNodeWithTag("migration_import_lexeme_count").assertIsDisplayed()
        composeRule.onNodeWithTag("migration_import_event_count").assertIsDisplayed()
        composeRule.onNodeWithTag("migration_import_audio_count").assertIsDisplayed()
        composeRule.onNodeWithTag("migration_import_audio_packed_summary").assertDoesNotExist()
        composeRule.onNodeWithTag("migration_import_counts").assertDoesNotExist()
        composeRule.onNodeWithTag("migration_import_verified")
            .assertIsDisplayed().assertTextContains("已核对备份内容", substring = true)
        composeRule.onAllNodes(hasText("1 个音频", substring = true)).assertCountEquals(0)
        composeRule.onNodeWithTag("migration_import_audio_relink_summary")
            .assertIsDisplayed().assertTextContains("1 首歌曲需要重新选择音频", substring = true)
        composeRule.onNodeWithTag("migration_import_conflict_0")
            .assertIsDisplayed().assertTextContains("本机已有这首歌曲", substring = true)
        composeRule.onNodeWithTag("migration_import_conflict_1")
            .assertIsDisplayed().assertTextContains("本机该词头已有默认词条", substring = true)
        composeRule.onNodeWithTag("migration_import_conflict_1")
            .assertTextContains("合并时保留本机选择", substring = true)
        composeRule.onNodeWithTag("migration_import_version").assertDoesNotExist()
        composeRule.onAllNodes(hasText("TRACK_UUID_EXISTS", substring = true)).assertCountEquals(0)
        composeRule.onAllNodes(hasText("track-a", substring = true)).assertCountEquals(0)
        composeRule.onAllNodes(hasText("schema", substring = true, ignoreCase = true)).assertCountEquals(0)
        composeRule.onNodeWithTag("migration_import_package_diagnostics").assertDoesNotExist()
        composeRule.onNodeWithTag("migration_import_diagnostics_toggle").performClick()
        composeRule.onNodeWithTag("migration_import_package_diagnostics").assertIsDisplayed()
        composeRule.onAllNodes(hasText("TRACK_UUID_EXISTS", substring = true)).assertCountEquals(1)
        composeRule.onAllNodes(hasText("track-a", substring = true)).assertCountEquals(2)
        composeRule.onNodeWithTag("migration_import_merge").assertIsEnabled().performClick()
        assertEquals(MigrationImportMode.MERGE, controller.confirmed)

        controller.emit(
            MigrationImportUiState(
                phase = MigrationImportPhase.READY,
                preview = preview(),
            ),
        )
        composeRule.onNodeWithTag("migration_import_replace").assertIsEnabled().performClick()
        assertEquals(MigrationImportMode.REPLACE, controller.confirmed)
    }

    @Test
    fun blockedPreviewDisablesBothWriteChoicesAndCancelLeavesNoConfirm() {
        val controller = FakeController()
        composeRule.setContent {
            MaterialTheme {
                MigrationImportControls(
                    controller = controller,
                    onRequestDocument = { handOff ->
                        handOff { ByteArrayInputStream(ByteArray(0)) }
                    },
                )
            }
        }
        composeRule.onNodeWithTag("migration_import_toggle").performClick()
        controller.emit(
            MigrationImportUiState(
                phase = MigrationImportPhase.READY,
                preview = preview(
                    conflicts = listOf(
                        MigrationImportConflict(
                            MigrationImportConflictKind.DUPLICATE_ID_IN_PACKAGE,
                            "duplicate",
                            "包内 UUID 重复",
                            blocking = true,
                        ),
                    ),
                ),
            ),
        )
        composeRule.onNodeWithTag("migration_import_blocked").assertIsDisplayed()
        composeRule.onAllNodes(hasText("DUPLICATE_ID_IN_PACKAGE", substring = true)).assertCountEquals(0)
        composeRule.onNodeWithTag("migration_import_merge").assertIsNotEnabled()
        composeRule.onNodeWithTag("migration_import_replace").assertIsNotEnabled()
        composeRule.onNodeWithTag("migration_import_cancel").performClick()
        assertEquals(1, controller.cancels)
        assertEquals(null, controller.confirmed)
    }

    @Test
    fun previewShowsVersionAndClipSummaryCountsBeforeWriting() {
        val controller = FakeController()
        composeRule.setContent {
            MaterialTheme {
                MigrationImportControls(
                    controller = controller,
                    onRequestDocument = { handOff ->
                        handOff { ByteArrayInputStream(ByteArray(0)) }
                    },
                )
            }
        }
        composeRule.onNodeWithTag("migration_import_toggle").performClick()
        controller.emit(
            MigrationImportUiState(
                phase = MigrationImportPhase.READY,
                preview = preview().copy(
                    summary = MigrationDataSummary(
                        tracks = 2,
                        lexemes = 2,
                        lyricVersions = 3,
                        practiceClips = 2,
                    ),
                ),
            ),
        )
        composeRule.onNodeWithTag("migration_import_version_count")
            .assertIsDisplayed().assertTextContains("歌词版本 3 个")
        composeRule.onNodeWithTag("migration_import_clip_count")
            .assertIsDisplayed().assertTextContains("练习片段 2 条")
        composeRule.onNodeWithTag("migration_import_merge").assertIsEnabled()
        composeRule.onNodeWithTag("migration_import_replace").assertIsEnabled()
    }

    /** T10 — the second repetition is previewed with both choices, local first. */
    @Test
    fun conflictingLyricAssignmentShowsBothChoicesAndPassesTheExplicitBackupChoice() {
        val controller = FakeController()
        composeRule.setContent {
            MaterialTheme {
                MigrationImportControls(
                    controller = controller,
                    onRequestDocument = { handOff ->
                        handOff { ByteArrayInputStream(ByteArray(0)) }
                    },
                )
            }
        }
        composeRule.onNodeWithTag("migration_import_toggle").performClick()
        val local = OccurrencePosition(
            trackUuid = "track-a",
            versionUuid = "version-a",
            lineKey = "ja|生生|1",
            utf16Start = 1,
            utf16End = 2,
        )
        controller.emit(
            MigrationImportUiState(
                phase = MigrationImportPhase.READY,
                preview = preview(
                    conflicts = listOf(
                        MigrationImportConflict(
                            MigrationImportConflictKind.OCCURRENCE_ASSIGNMENT_CONFLICT,
                            local.label(),
                            MigrationOccurrenceAssignment(
                                position = local,
                                localLexemeUuid = "lexeme-sei",
                                localLexemeLabel = "生（ja）",
                                localManuallyAssigned = true,
                                backupLexemeUuid = "lexeme-nama",
                                backupLexemeLabel = "生（なま）",
                                backupManuallyAssigned = false,
                            ).describe(),
                        ),
                    ),
                ).copy(
                    occurrenceAssignments = listOf(
                        MigrationOccurrenceAssignment(
                            position = local,
                            localLexemeUuid = "lexeme-sei",
                            localLexemeLabel = "生（ja）",
                            localManuallyAssigned = true,
                            backupLexemeUuid = "lexeme-nama",
                            backupLexemeLabel = "生（なま）",
                            backupManuallyAssigned = false,
                        ),
                    ),
                ),
            ),
        )
        composeRule.onNodeWithTag("migration_occurrence_assignment_summary").assertIsDisplayed()
        composeRule.onNodeWithTag("migration_occurrence_assignment_0")
            .assertTextContains("保留本机关联", substring = true)
            .assertTextContains("改用备份关联", substring = true)
        // The local link is the default and both write choices stay available.
        composeRule.onNodeWithTag("migration_occurrence_keep_0").assertIsDisplayed()
        composeRule.onNodeWithTag("migration_occurrence_backup_0").assertIsDisplayed()
        composeRule.onNodeWithTag("migration_import_merge").assertIsEnabled()
        composeRule.onNodeWithTag("migration_import_replace").assertIsEnabled()
        composeRule.onNodeWithTag("migration_import_merge").performClick()
        assertEquals(MigrationImportMode.MERGE, controller.confirmed)
        assertEquals(emptyMap<String, MigrationOccurrenceChoice>(), controller.confirmedChoices)

        composeRule.onNodeWithTag("migration_occurrence_backup_0").performClick()
        composeRule.onNodeWithTag("migration_import_merge").performClick()
        assertEquals(
            mapOf(local.label() to MigrationOccurrenceChoice.USE_BACKUP),
            controller.confirmedChoices,
        )
        composeRule.onNodeWithTag("migration_occurrence_keep_0").performClick()
        composeRule.onNodeWithTag("migration_import_merge").performClick()
        assertEquals(
            mapOf(local.label() to MigrationOccurrenceChoice.KEEP_LOCAL),
            controller.confirmedChoices,
        )
    }

    @Test
    fun missingPronunciationMediaShowsReimportGuidanceBeforeMergeOrReplaceAndCancel() {
        val controller = FakeController()
        composeRule.setContent {
            MaterialTheme {
                MigrationImportControls(
                    controller = controller,
                    onRequestDocument = { handOff ->
                        handOff { ByteArrayInputStream(ByteArray(0)) }
                    },
                )
            }
        }
        composeRule.onNodeWithTag("migration_import_toggle").performClick()
        controller.emit(
            MigrationImportUiState(
                phase = MigrationImportPhase.READY,
                preview = preview().copy(
                    pronunciationMedia = MigrationPronunciationMediaPreview(
                        personalRecordings = 2,
                        packCount = 2,
                        packRecordings = 3,
                        missingPersonalMedia = 1,
                        missingPackMedia = 2,
                    ),
                ),
            ),
        )
        composeRule.onNodeWithTag("migration_import_pronunciation_summary")
            .assertIsDisplayed().assertTextContains("个人发音 2 个", substring = true)
            .assertTextContains("发音包 2 个", substring = true)
            .assertTextContains("包内录音 3 条", substring = true)
        composeRule.onNodeWithTag("migration_import_missing_media_guidance")
            .assertIsDisplayed()
            .assertTextContains("管理发音", substring = true)
            .assertTextContains("发音库", substring = true)
        composeRule.onNodeWithTag("migration_import_merge").assertIsEnabled().performClick()
        assertEquals(MigrationImportMode.MERGE, controller.confirmed)
        composeRule.onNodeWithTag("migration_import_replace").assertIsEnabled().performClick()
        assertEquals(MigrationImportMode.REPLACE, controller.confirmed)
        composeRule.onNodeWithTag("migration_import_cancel").performClick()
        assertEquals(1, controller.cancels)
    }

    private fun preview(
        conflicts: List<MigrationImportConflict> = emptyList(),
    ) = MigrationImportPreview(
        exportedAt = 1L,
        appVersionName = "test-import",
        appVersionCode = 1L,
        schemaVersion = 1,
        mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
        summary = MigrationDataSummary(tracks = 2, lexemes = 2),
        conflicts = conflicts,
        audio = listOf(
            MigrationAudioImportItem(
                "track-a",
                MigrationAudioImportState.RELINK_REQUIRED,
                "仅元数据导出，需要重新关联",
                null,
            ),
        ),
        verifiedSections = listOf(VerifiedSection("tracks", 2, "sha")),
        verifiedAudioEntries = emptyList(),
    )

    private class FakeController : MigrationImportUiController {
        private val flow = MutableStateFlow(MigrationImportUiState())
        override val state: StateFlow<MigrationImportUiState> = flow
        var prepared: Boolean = false
        var confirmed: MigrationImportMode? = null
        var confirmedChoices: Map<String, MigrationOccurrenceChoice> = emptyMap()
        var cancels: Int = 0
        var retries: Int = 0

        fun emit(state: MigrationImportUiState) {
            flow.value = state
        }

        override fun prepare(openStream: () -> InputStream) {
            prepared = true
        }

        override fun confirm(
            mode: MigrationImportMode,
            occurrenceChoices: Map<String, MigrationOccurrenceChoice>,
        ) {
            confirmed = mode
            confirmedChoices = occurrenceChoices
        }

        override fun cancel() {
            cancels++
        }

        override fun retry() {
            retries++
        }
    }
}
