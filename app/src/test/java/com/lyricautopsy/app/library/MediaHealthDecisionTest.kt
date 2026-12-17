package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 24 · S1.03–04, S5.01–03, S6.02–04 · Stories 9–11, 48, 51–52 · Database §§2, 5–6.
 *
 * One media-health decision feeds library, details, practice and review.
 */
class MediaHealthDecisionTest {
    private class FakeProbe(
        var grant: Boolean = true,
        var readable: Boolean = true,
        var playable: Boolean = true,
        var appPrivate: Boolean = false,
    ) : MediaAccessProbe {
        var grantChecks = 0
        override fun hasPersistedReadPermission(uriString: String): Boolean {
            grantChecks += 1
            return grant
        }

        override fun canRead(uriString: String): Boolean = readable
        override fun containsAudioTrack(uriString: String): Boolean = playable
        override fun isAppPrivateFile(uriString: String): Boolean = appPrivate
    }

    private fun source(
        permissionState: String,
        healthState: String = MediaHealthState.HEALTHY.storageKey,
        locator: String = "content://provider/audio/1",
        permissionDetail: String? = null,
    ) = MediaSourceEntity(
        mediaSourceId = 1L,
        trackId = 7L,
        sourceKind = "LOCAL_FILE",
        locator = locator,
        healthState = healthState,
        permissionState = permissionState,
        permissionDetail = permissionDetail,
        createdAt = 1L,
    )

    @Test
    fun `persisted audio requires both the actual persisted grant and a playable stream`() {
        val source = source("PERSISTED")

        val healthy = source.toMediaHealthDecision(FakeProbe())
        assertTrue(healthy.isPlayable)
        assertFalse(healthy.isTemporary)
        assertEquals(MediaHealthState.HEALTHY, healthy.healthState)
        assertNull(healthy.detail)

        val noGrant = source.toMediaHealthDecision(FakeProbe(grant = false))
        assertTrue(noGrant.isUnavailable)
        assertEquals(MediaHealthState.STALE_PERMISSION, noGrant.healthState)
        assertTrue(noGrant.detail.orEmpty().contains("重新关联音频"))

        val unreadable = source.toMediaHealthDecision(FakeProbe(readable = false))
        assertTrue(unreadable.isUnavailable)
        assertEquals(MediaHealthState.ERROR, unreadable.healthState)
        assertTrue(unreadable.detail.orEmpty().contains("重新关联音频"))

        val noAudio = source.toMediaHealthDecision(FakeProbe(playable = false))
        assertTrue(noAudio.isUnavailable)
        assertEquals(MediaHealthState.ERROR, noAudio.healthState)
    }

    @Test
    fun `readable temporary audio is playable with the exact warning`() {
        val decision = source("NOT_PERSISTABLE").toMediaHealthDecision(FakeProbe(grant = false))

        assertTrue(decision.isPlayable)
        assertTrue(decision.isTemporary)
        assertEquals(MediaHealthState.NOT_PERSISTABLE, decision.healthState)
        assertEquals("仅临时可读，失效后可重新关联", decision.warning)
    }

    @Test
    fun `expired temporary access becomes unavailable and asks to relink`() {
        val expired = source("NOT_PERSISTABLE", healthState = MediaHealthState.NOT_PERSISTABLE.storageKey)
            .toMediaHealthDecision(FakeProbe(grant = false, readable = false))

        assertTrue(expired.isUnavailable)
        assertEquals(MediaHealthState.STALE_PERMISSION, expired.healthState)
        assertTrue(expired.detail.orEmpty().contains("重新关联音频"))
    }

    @Test
    fun `error and relink required sources are unavailable with their reason`() {
        val error = source(
            "ERROR",
            healthState = MediaHealthState.ERROR.storageKey,
            permissionDetail = "本地音频读取权限为错误状态",
        ).toMediaHealthDecision(FakeProbe())
        assertTrue(error.isUnavailable)
        assertEquals("本地音频读取权限为错误状态", error.detail)

        val relink = source(
            "RELINK_REQUIRED",
            healthState = MediaHealthState.STALE_PERMISSION.storageKey,
            permissionDetail = "迁移后需要重新关联音频",
        ).toMediaHealthDecision(FakeProbe())
        assertTrue(relink.isUnavailable)
        assertEquals("迁移后需要重新关联音频", relink.detail)

        val missingLocator = source("PERSISTED", locator = "  ").toMediaHealthDecision(FakeProbe())
        assertTrue(missingLocator.isUnavailable)
        assertTrue(missingLocator.detail.orEmpty().contains("重新关联音频"))
    }

    @Test
    fun `app private restore verifies ownership and access without a document grant`() {
        val probe = FakeProbe(grant = false, appPrivate = true)
        val source = source(
            "APP_PRIVATE",
            locator = "file:///data/user/0/com.lyricautopsy.app/files/migration-import-audio/a.mp3",
        )

        val available = source.toMediaHealthDecision(probe)
        assertTrue(available.isPlayable)
        assertFalse(available.isTemporary)
        assertEquals(0, probe.grantChecks)

        val foreign = source.toMediaHealthDecision(probe.copyAppPrivate(false))
        assertTrue(foreign.isUnavailable)
        assertTrue(foreign.detail.orEmpty().contains("重新关联音频"))

        val missing = source.toMediaHealthDecision(probe.copyReadable(false))
        assertTrue(missing.isUnavailable)
        assertEquals(MediaHealthState.STALE_PERMISSION, missing.healthState)
    }

    @Test
    fun `legacy lowercase persisted app private restore is verified the same way`() {
        val probe = FakeProbe(grant = false, appPrivate = true)
        val source = source(
            "persisted",
            locator = "file:///data/user/0/com.lyricautopsy.app/files/migration-import-audio/a.mp3",
        )

        val available = source.toMediaHealthDecision(probe)
        assertTrue(available.isPlayable)
        assertEquals(APP_PRIVATE_PERMISSION, available.permissionState)
        assertEquals(0, probe.grantChecks)

        val missing = source.toMediaHealthDecision(probe.copyReadable(false))
        assertTrue(missing.isUnavailable)
    }

    @Test
    fun `stored decision handles library temporary and unavailable states without a probe`() {
        val healthy = source("PERSISTED", healthState = "HEALTHY").toMediaHealthDecision()
        assertTrue(healthy.isPlayable)

        val legacyRestore = source("persisted", healthState = "HEALTHY").toMediaHealthDecision()
        assertTrue(legacyRestore.isPlayable)

        val appPrivate = source("APP_PRIVATE", healthState = "HEALTHY").toMediaHealthDecision()
        assertTrue(appPrivate.isPlayable)

        val temporary = source("NOT_PERSISTABLE", healthState = "NOT_PERSISTABLE").toMediaHealthDecision()
        assertTrue(temporary.isTemporary)
        assertEquals("仅临时可读，失效后可重新关联", temporary.warning)

        val stale = source("PERSISTED", healthState = "STALE_PERMISSION").toMediaHealthDecision()
        assertTrue(stale.isUnavailable)
        assertTrue(stale.detail.orEmpty().contains("重新关联音频"))

        val relink = source("RELINK_REQUIRED", healthState = "STALE_PERMISSION").toMediaHealthDecision()
        assertTrue(relink.isUnavailable)

        val error = source("ERROR", healthState = "ERROR").toMediaHealthDecision()
        assertTrue(error.isUnavailable)
    }

    private fun FakeProbe.copyAppPrivate(value: Boolean) = FakeProbe(
        grant = grant,
        readable = readable,
        playable = playable,
        appPrivate = value,
    )

    private fun FakeProbe.copyReadable(value: Boolean) = FakeProbe(
        grant = grant,
        readable = value,
        playable = playable,
        appPrivate = appPrivate,
    )
}
