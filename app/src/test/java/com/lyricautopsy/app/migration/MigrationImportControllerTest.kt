package com.lyricautopsy.app.migration

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T17 — the UI controller seam: preview is read-only, confirm is explicit, retry is safe. */
class MigrationImportControllerTest {
    @Test
    fun `preparing a preview never calls the write path`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val service = FakeService()
        try {
            val controller = MigrationImportController(service, scope)
            controller.prepare { ByteArrayInputStream(ByteArray(0)) }
            await { controller.state.value.phase == MigrationImportPhase.READY }

            assertEquals(1, service.previewCalls)
            assertTrue(service.confirmModes.isEmpty())
            assertEquals(2, controller.state.value.preview?.summary?.tracks)
            assertNull(controller.state.value.result)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `cancel drops the prepared import so no later confirm can write`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val service = FakeService()
        try {
            val controller = MigrationImportController(service, scope)
            controller.prepare { ByteArrayInputStream(ByteArray(0)) }
            await { controller.state.value.phase == MigrationImportPhase.READY }
            controller.cancel()

            assertEquals(MigrationImportPhase.CANCELLED, controller.state.value.phase)
            assertNull(controller.state.value.preview)
            assertFalse(controller.state.value.canRetry)
            controller.confirm(MigrationImportMode.MERGE)
            controller.retry()
            delay(20) // allow any launched job to run
            assertTrue(service.confirmModes.isEmpty())
            assertEquals(1, service.previewCalls)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `merge and replace are two distinct explicit confirmations`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val service = FakeService()
        try {
            val controller = MigrationImportController(service, scope)
            controller.prepare { ByteArrayInputStream(ByteArray(0)) }
            await { controller.state.value.phase == MigrationImportPhase.READY }
            controller.confirm(MigrationImportMode.MERGE)
            await { controller.state.value.phase == MigrationImportPhase.SUCCEEDED }
            assertEquals(MigrationImportMode.MERGE, controller.state.value.result?.mode)

            controller.prepare { ByteArrayInputStream(ByteArray(0)) }
            await { controller.state.value.phase == MigrationImportPhase.READY }
            controller.confirm(MigrationImportMode.REPLACE)
            await { controller.state.value.phase == MigrationImportPhase.SUCCEEDED }
            assertEquals(
                listOf(MigrationImportMode.MERGE, MigrationImportMode.REPLACE),
                service.confirmModes,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a failed confirm can be retried with the same prepared snapshot`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val service = FakeService(failFirstConfirm = true)
        try {
            val controller = MigrationImportController(service, scope)
            controller.prepare { ByteArrayInputStream(ByteArray(0)) }
            await { controller.state.value.phase == MigrationImportPhase.READY }
            controller.confirm(MigrationImportMode.MERGE)
            await { controller.state.value.phase == MigrationImportPhase.FAILED }
            assertTrue(controller.state.value.canRetry)
            assertTrue(controller.state.value.failure.orEmpty().contains("模拟写入失败"))

            controller.retry()
            await { controller.state.value.phase == MigrationImportPhase.SUCCEEDED }
            assertEquals(listOf(MigrationImportMode.MERGE, MigrationImportMode.MERGE), service.confirmModes)
            assertEquals(1, service.previewCalls)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a blocked preview cannot be confirmed`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val service = FakeService(blocked = true)
        try {
            val controller = MigrationImportController(service, scope)
            controller.prepare { ByteArrayInputStream(ByteArray(0)) }
            await { controller.state.value.phase == MigrationImportPhase.READY }
            assertTrue(controller.state.value.preview!!.isBlocked)
            controller.confirm(MigrationImportMode.REPLACE)
            delay(20)
            assertTrue(service.confirmModes.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    private suspend fun await(condition: () -> Boolean) {
        kotlinx.coroutines.withTimeout(2_000) {
            while (!condition()) delay(5)
        }
    }

    private class FakeService(
        private val failFirstConfirm: Boolean = false,
        private val blocked: Boolean = false,
    ) : MigrationImportService {
        var previewCalls: Int = 0
            private set
        val confirmModes = mutableListOf<MigrationImportMode>()
        val confirmChoices = mutableListOf<Map<String, MigrationOccurrenceChoice>>()
        private var failed = false

        override suspend fun preview(openStream: () -> InputStream): MigrationImportRead {
            previewCalls++
            val conflicts = if (blocked) {
                listOf(
                    MigrationImportConflict(
                        kind = MigrationImportConflictKind.DUPLICATE_ID_IN_PACKAGE,
                        identity = "duplicate",
                        detail = "重复",
                        blocking = true,
                    ),
                )
            } else {
                emptyList()
            }
            val preview = MigrationImportPreview(
                exportedAt = 1L,
                appVersionName = "fake",
                appVersionCode = 1L,
                schemaVersion = 1,
                mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
                summary = MigrationDataSummary(tracks = 2),
                conflicts = conflicts,
                audio = listOf(
                    MigrationAudioImportItem(
                        "track-a",
                        MigrationAudioImportState.RELINK_REQUIRED,
                        "需要重新关联",
                        null,
                    ),
                ),
                verifiedSections = emptyList(),
                verifiedAudioEntries = emptyList(),
            )
            val snapshot = MigrationImportSnapshot(
                packageValue = MigrationPackage(
                    MigrationManifest(1L, "fake", 1L, emptyMap(), MigrationDataSummary(tracks = 2),
                        MigrationMediaPolicy.METADATA_ONLY),
                    emptyMap(),
                ),
                tracks = emptyList(), lyricLines = emptyList(), lexemes = emptyList(),
                occurrences = emptyList(), languagePacks = emptyList(), reviewStates = emptyList(),
                reviewEvents = emptyList(), grammarPacks = emptyList(), userContent = emptyList(),
                audioFiles = emptyList(),
            )
            return MigrationImportRead.Ready(preview, snapshot)
        }

        override suspend fun confirm(
            prepared: MigrationImportPrepared,
            mode: MigrationImportMode,
            occurrenceChoices: Map<String, MigrationOccurrenceChoice>,
        ): MigrationImportResult {
            confirmModes += mode
            confirmChoices += occurrenceChoices
            if (failFirstConfirm && !failed) {
                failed = true
                throw IOException("模拟写入失败")
            }
            return MigrationImportResult(mode, 2, 0, 2, 0, 2, 1, 1)
        }
    }
}
