package com.lyricautopsy.app.pronunciation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PronunciationResourcesTest {
    private class RecordingLauncher(
        private val result: ExternalLinkLaunchResult = ExternalLinkLaunchResult.OPENED,
    ) : ExternalLinkLauncher {
        val urls = mutableListOf<String>()

        override fun launch(url: String): ExternalLinkLaunchResult {
            urls += url
            return result
        }
    }

    @Test
    fun shippedCatalogOffersBothLanguagesAndAllEditionsAsUnreleased() {
        val catalog = PronunciationResourceCatalog.default()

        assertEquals(
            listOf("日语 · 8,000 词", "英语 · 5,000 词"),
            PronunciationLanguage.entries.map { it.targetLabel },
        )
        PronunciationLanguage.entries.forEach { language ->
            val resources = catalog.resourcesFor(language)
            assertEquals(
                listOf(ResourceKind.DICTIONARY, ResourceKind.AUDIO, ResourceKind.COMBINED),
                resources.map { it.kind },
            )
            resources.forEach { resource ->
                assertEquals(ResourceDestination.Unreleased, resource.destination)
                assertFalse(resource.isVerified)
                assertEquals("未发布", resource.statusLabel)
            }
        }
    }

    @Test
    fun verifiedDestinationIsDistinctAndMustBeHttps() {
        val url = "https://example.test/lyricautopsy/ja-combined.zip"
        val catalog = PronunciationResourceCatalog.withVerified(
            PronunciationLanguage.JAPANESE,
            ResourceKind.COMBINED,
            url,
        )

        val verified = catalog.resource(PronunciationLanguage.JAPANESE, ResourceKind.COMBINED)
        assertTrue(verified.isVerified)
        assertEquals(ResourceDestination.Verified(url), verified.destination)
        assertEquals("已验证 · 外部浏览器", verified.statusLabel)

        val unreleased = catalog.resource(PronunciationLanguage.JAPANESE, ResourceKind.DICTIONARY)
        assertFalse(unreleased.isVerified)
        assertEquals("未发布", unreleased.statusLabel)
        assertEquals(
            ResourceDestination.Unreleased,
            catalog.resource(PronunciationLanguage.ENGLISH, ResourceKind.COMBINED).destination,
        )

        assertThrows(IllegalArgumentException::class.java) {
            ResourceDestination.Verified("http://example.test/insecure.zip")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ResourceDestination.Verified("https://")
        }
    }

    @Test
    fun unreleasedTapNeverCallsLauncherAndExplainsWhy() {
        val launcher = RecordingLauncher()
        val links = PronunciationResourceLinks(launcher)
        val resource = PronunciationResourceCatalog.default()
            .resource(PronunciationLanguage.JAPANESE, ResourceKind.COMBINED)

        val outcome = links.open(resource)

        assertTrue(outcome is ResourceLinkOutcome.Unreleased)
        assertTrue(launcher.urls.isEmpty())
        assertTrue(outcome.message.contains("尚未发布"))
    }

    @Test
    fun verifiedTapLaunchesOnlyTheSelectedExactUrlOnce() {
        val url = "https://example.test/lyricautopsy/en-audio.zip"
        val catalog = PronunciationResourceCatalog.withVerified(
            PronunciationLanguage.ENGLISH,
            ResourceKind.AUDIO,
            url,
        )
        val launcher = RecordingLauncher()
        val links = PronunciationResourceLinks(launcher)

        val outcome = links.open(catalog.resource(PronunciationLanguage.ENGLISH, ResourceKind.AUDIO))

        assertTrue(outcome is ResourceLinkOutcome.Opened)
        assertEquals(url, (outcome as ResourceLinkOutcome.Opened).url)
        assertEquals(listOf(url), launcher.urls)
        assertTrue(outcome.message.contains("外部浏览器"))

        links.open(catalog.resource(PronunciationLanguage.ENGLISH, ResourceKind.COMBINED))
        assertEquals(listOf(url), launcher.urls)
    }

    @Test
    fun noBrowserReportsClearMessageAndReturningLeavesStateUntouched() {
        val url = "https://example.test/lyricautopsy/ja-dictionary.zip"
        val catalog = PronunciationResourceCatalog.withVerified(
            PronunciationLanguage.JAPANESE,
            ResourceKind.DICTIONARY,
            url,
        )
        val launcher = RecordingLauncher(ExternalLinkLaunchResult.NO_BROWSER)
        val links = PronunciationResourceLinks(launcher)
        val installed = InstalledResourceSummary(
            dictionaryEntries = 2,
            pronunciationPacks = 1,
            pronunciationRecordings = 3,
        )
        val initial = PronunciationLibraryState(
            selectedLanguage = PronunciationLanguage.ENGLISH,
            installedByLanguage = mapOf(
                PronunciationLanguage.JAPANESE to installed,
                PronunciationLanguage.ENGLISH to InstalledResourceSummary(dictionaryEntries = 1),
            ),
        )

        val outcome = links.open(catalog.resource(PronunciationLanguage.JAPANESE, ResourceKind.DICTIONARY))
        assertTrue(outcome is ResourceLinkOutcome.NoBrowser)
        assertTrue(outcome.message.contains("未找到可用的浏览器"))
        assertEquals(listOf(url), launcher.urls)

        val afterOpen = initial.withLinkOutcome(outcome)
        assertEquals(outcome.message, afterOpen.notice)
        assertEquals(PronunciationLanguage.ENGLISH, afterOpen.selectedLanguage)
        assertEquals(initial.installedByLanguage, afterOpen.installedByLanguage)

        val afterReturn = afterOpen.onExternalReturn()
        assertEquals(afterOpen, afterReturn)
        assertEquals(installed, afterReturn.installedByLanguage?.get(PronunciationLanguage.JAPANESE))
        assertEquals(1, launcher.urls.size)
    }

    @Test
    fun languageSelectionAndInstalledSummaryStayIndependentOfLinks() {
        val launcher = RecordingLauncher()
        val links = PronunciationResourceLinks(launcher)
        val japanese = InstalledResourceSummary(dictionaryEntries = 4)
        val unreleased = PronunciationResourceCatalog.default()
            .resource(PronunciationLanguage.JAPANESE, ResourceKind.AUDIO)
        val state = PronunciationLibraryState()
            .withInstalled(PronunciationLanguage.JAPANESE, japanese)
            .withLinkOutcome(links.open(unreleased))

        val switched = state.selectLanguage(PronunciationLanguage.ENGLISH)

        assertEquals(PronunciationLanguage.ENGLISH, switched.selectedLanguage)
        assertEquals(null, switched.notice)
        assertEquals(mapOf(PronunciationLanguage.JAPANESE to japanese), switched.installedByLanguage)
        assertTrue(switched.installed.isEmpty)
        assertFalse(japanese.isEmpty)
        assertEquals("词典 4 词 · 发音包 0 · 录音 0 条", japanese.summaryLine)
        assertTrue(launcher.urls.isEmpty())
    }
}
