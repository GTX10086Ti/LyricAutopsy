package com.lyricautopsy.app.migration

import com.lyricautopsy.app.usercontent.JsonException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ticket 28: portable pronunciation packs, recordings and links codecs. */
class MigrationPronunciationMediaCodecTest {
    private val sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    private val pack = ExportedPronunciationPack(
        packUuid = "pack-uuid-a",
        language = "ja",
        packageId = "ja-core",
        version = "1.2.0",
        displayName = "日语基础包",
        enabled = true,
        priority = 0,
    )
    private val personal = ExportedPronunciationRecording(
        recordingUuid = "rec-a",
        packUuid = null,
        sourceId = null,
        normalizedForm = "残る",
        readingKey = "のこる",
        label = "我的慢读",
        sourceOrder = 0,
        contentSha256 = sha,
        byteSize = 2048L,
        durationMs = 600L,
        mediaIncluded = true,
    )
    private val packRecording = personal.copy(
        recordingUuid = "rec-pack",
        packUuid = "pack-uuid-a",
        sourceId = "nokoru-slow",
        label = "慢速示范",
        mediaIncluded = false,
    )
    private val personalLink = ExportedPronunciationLink(
        lexemeExternalUuid = "lexeme-a",
        dictionarySource = null,
        language = "ja",
        normalizedForm = "残る",
        displayForm = "残る",
        recordingUuid = "rec-a",
        kind = "PERSONAL",
        customLabel = "自录",
        sortOrder = 3,
        preferred = 1,
    )
    private val packLink = ExportedPronunciationLink(
        lexemeExternalUuid = null,
        dictionarySource = "BUILTIN",
        language = "ja",
        normalizedForm = "残る",
        displayForm = "残る",
        recordingUuid = "rec-pack",
        kind = "AUTO_STAR",
        customLabel = null,
        sortOrder = 0,
        preferred = null,
    )

    @Test
    fun roundTripPreservesPortableIdentitiesLabelsAndPreferences() {
        assertEquals(
            listOf(pack),
            MigrationPronunciationPacks.decodeSection(MigrationPronunciationPacks.encodeSection(listOf(pack))),
        )
        val recordings = listOf(personal, packRecording)
        assertEquals(
            recordings,
            MigrationPronunciationRecordings.decodeSection(
                MigrationPronunciationRecordings.encodeSection(recordings),
            ),
        )
        val links = listOf(personalLink, packLink)
        assertEquals(
            links.sortedBy { it.identityKey() },
            MigrationPronunciationLinks.decodeSection(MigrationPronunciationLinks.encodeSection(links))
                .sortedBy { it.identityKey() },
        )
        val text = MigrationPronunciationLinks.encodeSection(links)
        assertTrue(text.contains("\"preferred\":1"))
        assertTrue(text.contains("\"preferred\":null"))
        assertFalse(text.contains("relativePath"))
        assertFalse(text.contains("targetId"))
        assertFalse(text.contains("lexemeId"))
    }

    @Test
    fun rejectsDuplicateIdentitiesAndInvalidOwners() {
        assertThrows(JsonException::class.java) {
            MigrationPronunciationPacks.decodeSection(
                MigrationPronunciationPacks.encodeSection(listOf(pack, pack)),
            )
        }
        assertThrows(JsonException::class.java) {
            MigrationPronunciationPacks.decodeSection(
                MigrationPronunciationPacks.encodeSection(listOf(pack, pack.copy(packUuid = "other"))),
            )
        }
        assertThrows(JsonException::class.java) {
            MigrationPronunciationRecordings.decodeSection(
                MigrationPronunciationRecordings.encodeSection(listOf(personal, personal.copy(label = "另一份"))),
            )
        }
        assertThrows(JsonException::class.java) {
            MigrationPronunciationRecordings.decodeSection(
                MigrationPronunciationRecordings.encodeSection(
                    listOf(personal.copy(contentSha256 = "BAD")),
                ),
            )
        }
        assertThrows(JsonException::class.java) {
            MigrationPronunciationLinks.decodeSection(
                MigrationPronunciationLinks.encodeSection(
                    listOf(personalLink, personalLink.copy(kind = "CONFIRMED")),
                ),
            )
        }
        val zeroPreferred = MigrationPronunciationLinks.encodeSection(listOf(personalLink.copy(preferred = 0)))
        assertThrows(JsonException::class.java) {
            MigrationPronunciationLinks.decodeSection(zeroPreferred)
        }
        assertNull(
            MigrationPronunciationLinks.rejectionReason(
                listOf(personalLink),
                allowedRecordingUuids = setOf("rec-a"),
                allowedLexemeUuids = setOf("lexeme-a"),
            ),
        )
        assertTrue(
            MigrationPronunciationLinks.rejectionReason(
                listOf(personalLink),
                allowedRecordingUuids = setOf("rec-pack"),
                allowedLexemeUuids = setOf("lexeme-a"),
            )?.contains("rec-a") == true,
        )
        assertTrue(
            MigrationPronunciationPacks.rejectionReason(listOf(pack.copy(language = "xx")))
                ?.contains("xx") == true,
        )
    }

    @Test
    fun audioSectionAcceptsOnlyConsistentPronunciationEntries() {
        val entry = ExportedAudioFile(
            trackUuid = "rec-a",
            sourceKind = MigrationPronunciationMedia.SOURCE_KIND,
            sourceLocator = ExportedLocator("pronunciation://rec-a", "REMOTE_URI", false, true, "bytes"),
            originalFileName = "rec-a.mp3",
            entryName = MigrationPronunciationMedia.entryName("rec-a", "mp3"),
            byteSize = 2048L,
            sha256 = sha,
            status = MigrationAudioExport.INCLUDED,
            reason = null,
        )
        assertNull(MigrationAudioExport.rejectionReason(listOf(entry)))
        assertTrue(
            MigrationAudioExport.rejectionReason(listOf(entry.copy(entryName = "audio/rec-a.mp3")))
                ?.contains("pronunciation/") == true,
        )
        assertTrue(
            MigrationAudioExport.rejectionReason(listOf(entry.copy(sourceKind = "TRACK")))
                ?.contains("PRONUNCIATION_MEDIA") == true,
        )
        assertTrue(
            MigrationAudioExport.rejectionReason(listOf(entry.copy(trackUuid = "rec-other")))
                ?.contains("不一致") == true,
        )
        assertTrue(
            MigrationAudioExport.rejectionReason(
                listOf(entry, entry.copy(trackUuid = "rec-b", entryName = "pronunciation/rec-b.mp3")),
            ) == null,
        )
    }

    @Test
    fun missingMediaGuidanceDescribesBothPersonalAndPackSupplyPaths() {
        val preview = MigrationPronunciationMediaPreview(
            personalRecordings = 2,
            packCount = 1,
            packRecordings = 3,
            missingPersonalMedia = 2,
            missingPackMedia = 3,
        )
        assertTrue(preview.hasMissingMedia)
        val guidance = preview.reimportGuidance()
        assertTrue(guidance.contains("管理发音"))
        assertTrue(guidance.contains("发音库"))
        assertTrue(guidance.contains("2 个个人发音文件"))
        assertTrue(guidance.contains("3 条发音包录音"))
        assertFalse(MigrationPronunciationMediaPreview().hasMissingMedia)
    }
}
