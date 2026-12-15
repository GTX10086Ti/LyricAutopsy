package com.lyricautopsy.app.audioimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioImportDraftFactoryTest {
    private class FakeEnvironment(
        private val displayName: String = "song.flac",
        private val persistError: String? = null,
        private val persistRuntimeError: String? = null,
        private val persistedAfterTake: Boolean = true,
        private val mimeType: String? = "audio/flac",
        private val readable: Boolean = true,
        private val hasAudioTrack: Boolean = true,
    ) : AudioImportEnvironment {
        var persistCalls = 0
            private set

        override fun resolveDisplayName(uriString: String): String = displayName
        override fun resolveMimeType(uriString: String): String? = mimeType
        override fun canRead(uriString: String): Boolean = readable
        override fun containsAudioTrack(uriString: String): Boolean = hasAudioTrack

        override fun persistReadPermission(uriString: String) {
            persistCalls += 1
            persistError?.let { throw SecurityException(it) }
            persistRuntimeError?.let { throw IllegalStateException(it) }
        }

        override fun hasPersistedReadPermission(uriString: String): Boolean = persistedAfterTake
    }

    @Test
    fun `MP3 FLAC and common audio MIME types are offered to SAF`() {
        val accepted = AudioImportMimeTypes.ACCEPTED.toSet()

        assertTrue(accepted.contains("audio/*"))
        assertTrue(accepted.contains("audio/mpeg"))
        assertTrue(accepted.contains("audio/mp3"))
        assertTrue(accepted.contains("audio/flac"))
        assertTrue(accepted.contains("audio/x-flac"))
        listOf("audio/aac", "audio/mp4", "audio/x-m4a", "audio/ogg", "audio/wav", "audio/x-wav")
            .forEach { assertTrue(accepted.contains(it)) }
        assertFalse(accepted.contains("text/plain"))
        assertTrue(AudioImportMimeTypes.isAccepted("AUDIO/FLAC"))
    }

    @Test
    fun `persists read permission when provider allows it`() {
        val environment = FakeEnvironment()
        val factory = AudioImportDraftFactory(environment)

        val draft = factory.createDraft(
            uriString = "content://provider/audio/17",
            grant = UriGrantSnapshot(
                hasReadPermission = true,
                canPersistReadPermission = true,
            ),
        )

        assertEquals(1, environment.persistCalls)
        assertEquals(AudioUriPermissionState.Persisted, draft.permissionState)
        assertEquals("song.flac", draft.fileName)
        assertTrue(draft.canProceedToLyrics)
    }

    @Test
    fun `display name resolution rejects uri values and unknown filename fallback`() {
        assertEquals(
            "Harbor Lights.flac",
            AudioImportDraftFactory(FakeEnvironment(displayName = "Harbor Lights.flac"))
                .resolveDisplayName("content://provider/audio/8129"),
        )
        assertEquals(
            null,
            AudioImportDraftFactory(FakeEnvironment(displayName = "未知文件名"))
                .resolveDisplayName("content://provider/audio/8129"),
        )
        assertEquals(
            null,
            AudioImportDraftFactory(FakeEnvironment(displayName = "content://provider/audio/8129"))
                .resolveDisplayName("content://provider/audio/8129"),
        )
    }

    @Test
    fun `exposes not-persistable state instead of silently failing`() {
        val environment = FakeEnvironment(persistError = "provider does not support persistence")
        val factory = AudioImportDraftFactory(environment)

        val draft = factory.createDraft(
            uriString = "content://provider/audio/18",
            grant = UriGrantSnapshot(
                hasReadPermission = true,
                canPersistReadPermission = false,
            ),
        )

        assertEquals(1, environment.persistCalls)
        assertEquals(AudioUriPermissionState.NotPersistable, draft.permissionState)
        assertTrue(draft.canProceedToLyrics)
    }

    @Test
    fun `persists when provider succeeds even without persistable grant flag`() {
        val environment = FakeEnvironment()
        val factory = AudioImportDraftFactory(environment)

        val draft = factory.createDraft(
            uriString = "content://provider/audio/22",
            grant = UriGrantSnapshot(
                hasReadPermission = true,
                canPersistReadPermission = false,
            ),
        )

        assertEquals(1, environment.persistCalls)
        assertEquals(AudioUriPermissionState.Persisted, draft.permissionState)
    }

    @Test
    fun `missing read grant is an explicit error that blocks next step`() {
        val factory = AudioImportDraftFactory(FakeEnvironment())

        val draft = factory.createDraft(
            uriString = "content://provider/audio/19",
            grant = UriGrantSnapshot(
                hasReadPermission = false,
                canPersistReadPermission = true,
            ),
        )

        assertTrue(draft.permissionState is AudioUriPermissionState.Error)
        assertFalse(draft.canProceedToLyrics)
    }

    @Test
    fun `failed take persistable permission is an explicit error`() {
        val factory = AudioImportDraftFactory(FakeEnvironment(persistError = "provider refused"))

        val draft = factory.createDraft(
            uriString = "content://provider/audio/20",
            grant = UriGrantSnapshot(
                hasReadPermission = true,
                canPersistReadPermission = true,
            ),
        )

        val state = draft.permissionState as AudioUriPermissionState.Error
        assertTrue(state.message.contains("内部存储"))
        assertFalse(state.message.contains("provider refused"))
        assertFalse(state.message.contains("content://"))
        assertFalse(draft.canProceedToLyrics)
    }

    @Test
    fun `persist permission failures share one actionable recovery message`() {
        val grant = UriGrantSnapshot(hasReadPermission = true, canPersistReadPermission = true)
        val securityFailure = AudioImportDraftFactory(
            FakeEnvironment(persistError = "provider refused"),
        ).createDraft("content://provider/audio/security", grant)
        val runtimeFailure = AudioImportDraftFactory(
            FakeEnvironment(persistRuntimeError = "provider unavailable"),
        ).createDraft("content://provider/audio/runtime", grant)

        val securityMessage = (securityFailure.permissionState as AudioUriPermissionState.Error).message
        val runtimeMessage = (runtimeFailure.permissionState as AudioUriPermissionState.Error).message
        assertEquals(securityMessage, runtimeMessage)
        assertTrue(securityMessage.contains("内部存储"))
    }

    @Test
    fun `unconfirmed persisted permission is an explicit error`() {
        val factory = AudioImportDraftFactory(
            FakeEnvironment(persistedAfterTake = false),
        )

        val draft = factory.createDraft(
            uriString = "content://provider/audio/21",
            grant = UriGrantSnapshot(
                hasReadPermission = true,
                canPersistReadPermission = true,
            ),
        )

        assertTrue(draft.permissionState is AudioUriPermissionState.Error)
        assertFalse(draft.canProceedToLyrics)
    }

    @Test
    fun `rejects a readable non audio document and offers actionable error state`() {
        val factory = AudioImportDraftFactory(
            FakeEnvironment(displayName = "notes.pdf", mimeType = "application/pdf"),
        )

        val draft = factory.createDraft(
            "content://provider/file/1",
            UriGrantSnapshot(hasReadPermission = true, canPersistReadPermission = true),
        )

        assertTrue((draft.permissionState as AudioUriPermissionState.Error).message.contains("音频"))
        assertFalse(draft.canProceedToLyrics)
    }

    @Test
    fun `accepts provider MIME variants when filename identifies local audio`() {
        val factory = AudioImportDraftFactory(
            FakeEnvironment(displayName = "local-track.m4a", mimeType = "application/octet-stream"),
        )

        val draft = factory.createDraft(
            "content://provider/file/2",
            UriGrantSnapshot(hasReadPermission = true, canPersistReadPermission = false),
        )

        assertTrue(draft.canProceedToLyrics)
    }

    @Test
    fun `rejects a readable audio labeled empty or undecodable document`() {
        val factory = AudioImportDraftFactory(
            FakeEnvironment(displayName = "silent.mp3", mimeType = "audio/mpeg", hasAudioTrack = false),
        )

        val draft = factory.createDraft(
            "content://provider/file/3",
            UriGrantSnapshot(hasReadPermission = true, canPersistReadPermission = true),
        )

        assertTrue((draft.permissionState as AudioUriPermissionState.Error).message.contains("可播放的音频"))
        assertFalse(draft.canProceedToLyrics)
    }

    @Test
    fun `accepts a generic MIME stream that actually opens and has a playable audio track`() {
        listOf(null, "", "application/octet-stream", "binary/octet-stream", "*/*").forEach { mime ->
            val factory = AudioImportDraftFactory(
                FakeEnvironment(displayName = "recording.bin", mimeType = mime),
            )

            val draft = factory.createDraft(
                "content://provider/file/generic",
                UriGrantSnapshot(hasReadPermission = true, canPersistReadPermission = false),
            )

            assertTrue("MIME $mime should proceed to stream validation", draft.canProceedToLyrics)
            assertEquals("recording.bin", draft.fileName)
            assertEquals(AudioUriPermissionState.Persisted, draft.permissionState)
        }
    }

    @Test
    fun `generic MIME still rejects unreadable or non playable streams`() {
        val unreadable = AudioImportDraftFactory(
            FakeEnvironment(displayName = "recording.bin", mimeType = "application/octet-stream", readable = false),
        ).createDraft(
            "content://provider/file/unreadable",
            UriGrantSnapshot(hasReadPermission = true, canPersistReadPermission = false),
        )
        val silent = AudioImportDraftFactory(
            FakeEnvironment(displayName = "recording.bin", mimeType = "application/octet-stream", hasAudioTrack = false),
        ).createDraft(
            "content://provider/file/silent",
            UriGrantSnapshot(hasReadPermission = true, canPersistReadPermission = false),
        )

        assertTrue((unreadable.permissionState as AudioUriPermissionState.Error).message.contains("无法读取"))
        assertFalse(unreadable.canProceedToLyrics)
        assertTrue((silent.permissionState as AudioUriPermissionState.Error).message.contains("可播放的音频"))
        assertFalse(silent.canProceedToLyrics)
    }

    @Test
    fun `known non audio MIME rejects before stream probing even when readable`() {
        val factory = AudioImportDraftFactory(
            FakeEnvironment(displayName = "recording.flac", mimeType = "application/pdf"),
        )

        val draft = factory.createDraft(
            "content://provider/file/4",
            UriGrantSnapshot(hasReadPermission = true, canPersistReadPermission = true),
        )

        assertTrue((draft.permissionState as AudioUriPermissionState.Error).message.contains("不是可识别的音频文件"))
        assertFalse(draft.canProceedToLyrics)
    }
}
