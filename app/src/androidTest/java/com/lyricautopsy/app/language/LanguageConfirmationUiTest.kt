package com.lyricautopsy.app.language

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.library.ImportState
import com.lyricautopsy.app.library.MediaHealthSnapshot
import com.lyricautopsy.app.library.TrackImportPersistenceSection
import com.lyricautopsy.app.library.TrackImportRepository
import com.lyricautopsy.app.library.TrackImportResult
import com.lyricautopsy.app.library.TrackRelinkResult
import com.lyricautopsy.app.lyricimport.LrcParseResult
import com.lyricautopsy.app.lyricimport.ParsedLyricLine
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.trackbundle.AudioMetadata
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackBundleFingerprint
import com.lyricautopsy.app.trackbundle.TrackLyrics
import com.lyricautopsy.app.trackbundle.TrackMediaLocator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanguageConfirmationUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun userCanManuallySelectEnglishOrJapaneseAndMarkMixedSong() {
        val detection = LanguageDetector.detect(listOf("Hello world", "Good morning"))
        val selected = mutableStateOf<SupportedLanguage?>(null)
        val mixed = mutableStateOf(false)
        val confirmed = mutableStateOf(false)
        composeRule.setContent {
            MaterialTheme {
                LanguageConfirmationSection(
                    detection = detection,
                    selectedLanguage = selected.value,
                    isMixedLanguage = mixed.value,
                    confirmed = confirmed.value,
                    // Picking a chip is itself the explicit confirmation.
                    onSelectLanguage = {
                        selected.value = it
                        confirmed.value = true
                    },
                    onMixedLanguageChange = { mixed.value = it },
                    onConfirmLanguage = { confirmed.value = true },
                )
            }
        }

        composeRule.onNodeWithTag("language_confirmation_section").assertIsDisplayed()
        composeRule.onNodeWithText("检测：英语（置信度 100%）").assertIsDisplayed()
        composeRule.onNodeWithTag("language_suggestion").assertIsDisplayed()
        composeRule.onNodeWithTag("select_language_en").assertIsNotSelected()
        composeRule.onNodeWithTag("select_language_ja").assertIsNotSelected()

        composeRule.onNodeWithTag("select_language_en").performClick()
        composeRule.onNodeWithTag("select_language_en").assertIsSelected()
        composeRule.onNodeWithTag("select_language_ja").assertIsNotSelected()
        composeRule.onNodeWithTag("language_confirmation_status")
            .assert(hasText("已确认语言：英语（en）", substring = true))

        composeRule.onNodeWithTag("select_language_ja").performClick()
        composeRule.onNodeWithTag("select_language_ja").assertIsSelected()
        composeRule.onNodeWithTag("select_language_en").assertIsNotSelected()
        composeRule.onNodeWithTag("language_confirmation_status")
            .assert(hasText("已确认语言：日语（ja）", substring = true))

        composeRule.onNodeWithTag("mixed_language_toggle").performClick()
        composeRule.onNodeWithTag("language_confirmation_status")
            .assert(hasText("混合语言", substring = true))
    }

    @Test
    fun highConfidenceSuggestionStillNeedsExplicitConfirmation() {
        // Detection is 100% confident, yet that is only a suggestion.
        val detection = LanguageDetector.detect(listOf("Hello world", "Good morning"))
        val confirmed = mutableStateOf(false)
        var confirmClicks = 0
        composeRule.setContent {
            MaterialTheme {
                LanguageConfirmationSection(
                    detection = detection,
                    selectedLanguage = SupportedLanguage.ENGLISH,
                    isMixedLanguage = false,
                    confirmed = confirmed.value,
                    onSelectLanguage = {},
                    onMixedLanguageChange = {},
                    onConfirmLanguage = {
                        confirmClicks += 1
                        confirmed.value = true
                    },
                )
            }
        }

        composeRule.onNodeWithTag("language_suggestion")
            .assert(hasText("建议：英语", substring = true))
        composeRule.onNodeWithTag("language_suggestion").assertIsDisplayed()

        composeRule.onNodeWithTag("confirm_language").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(1, confirmClicks)
        composeRule.onNodeWithTag("language_confirmation_status")
            .assert(hasText("已确认语言：英语（en）", substring = true))
        composeRule.onNodeWithTag("language_suggestion").assertDoesNotExist()
        composeRule.onNodeWithTag("confirm_language").assertDoesNotExist()
    }

    @Test
    fun languageControlsAreDisabledWhileImportIsWriting() {
        composeRule.setContent {
            MaterialTheme {
                LanguageConfirmationSection(
                    detection = LanguageDetector.detect(listOf("Hello world")),
                    selectedLanguage = SupportedLanguage.ENGLISH,
                    isMixedLanguage = false,
                    confirmed = true,
                    onSelectLanguage = {},
                    onMixedLanguageChange = {},
                    onConfirmLanguage = {},
                    interactionEnabled = false,
                )
            }
        }

        composeRule.onNodeWithTag("select_language_en").assertIsNotEnabled()
        composeRule.onNodeWithTag("mixed_language_toggle").assertIsNotEnabled()
    }

    @Test
    fun undetectableLanguageShowsManualPromptAndNoPreselection() {
        val detection = LanguageDetector.detect(listOf("123 !!!"))
        composeRule.setContent {
            MaterialTheme {
                LanguageConfirmationSection(
                    detection = detection,
                    selectedLanguage = null,
                    isMixedLanguage = false,
                    confirmed = false,
                    onSelectLanguage = {},
                    onMixedLanguageChange = {},
                    onConfirmLanguage = {},
                )
            }
        }

        composeRule.onNodeWithText("检测：未能确定语言", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("language_manual_required").assertIsDisplayed()
        composeRule.onNodeWithTag("language_confirmation_status").assertDoesNotExist()
        // Nothing is selected, so the confirm action stays disabled.
        composeRule.onNodeWithTag("confirm_language").assertIsNotEnabled()
    }

    @Test
    fun unconfirmedLanguageBlocksSaveAndConfirmedLanguagePersistsSelection() {
        val repository = RecordingRepository()
        val state = mutableStateOf<ImportState>(ImportState.Waiting)
        val gate = mutableStateOf(LanguageGate.Unconfirmed)
        composeRule.setContent {
            MaterialTheme {
                TrackImportPersistenceSection(
                    bundle = sampleBundle(),
                    repository = repository,
                    importState = state.value,
                    onImportStateChange = { state.value = it },
                    onReselectFiles = {},
                    languageGate = gate.value,
                )
            }
        }

        composeRule.onNodeWithTag("save_track_to_library").assertIsNotEnabled()
        composeRule.onNodeWithTag("save_blocked_by_language_reason").assertIsDisplayed()

        // A confident detection only preselects the language; saving stays blocked
        // until the user confirms it explicitly.
        gate.value = LanguageGate(
            primaryLanguage = SupportedLanguage.JAPANESE,
            isMixedLanguage = true,
            lineLanguages = listOf("en", "ja"),
            confirmed = false,
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("save_track_to_library").assertIsNotEnabled()
        composeRule.onNodeWithTag("save_blocked_by_language_reason").assertIsDisplayed()
        assertEquals(0, repository.persistCalls)

        gate.value = LanguageGate(
            primaryLanguage = SupportedLanguage.JAPANESE,
            isMixedLanguage = true,
            lineLanguages = listOf("en", "ja"),
            confirmed = true,
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("save_track_to_library").assertIsEnabled().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { repository.persistCalls == 1 }

        assertEquals("ja", repository.lastPrimaryLanguage)
        assertTrue(repository.lastIsMixedLanguage)
        assertEquals(listOf("en", "ja"), repository.lastLineLanguages)
        composeRule.onNodeWithTag("save_blocked_by_language_reason").assertDoesNotExist()
    }

    @Test
    fun confirmingTheLanguageUnlocksSaveAndPersistsTheChosenTag() {
        val repository = RecordingRepository()
        val detection = LanguageDetector.detect(listOf("Hello world", "Good morning"))
        composeRule.setContent {
            val selected = remember { mutableStateOf<SupportedLanguage?>(SupportedLanguage.ENGLISH) }
            val confirmed = remember { mutableStateOf(false) }
            val state = remember { mutableStateOf<ImportState>(ImportState.Waiting) }
            MaterialTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    LanguageConfirmationSection(
                        detection = detection,
                        selectedLanguage = selected.value,
                        isMixedLanguage = false,
                        confirmed = confirmed.value,
                        onSelectLanguage = {
                            selected.value = it
                            confirmed.value = true
                        },
                        onMixedLanguageChange = {},
                        onConfirmLanguage = { confirmed.value = true },
                    )
                    TrackImportPersistenceSection(
                        bundle = sampleBundle(),
                        repository = repository,
                        importState = state.value,
                        onImportStateChange = { state.value = it },
                        onReselectFiles = {},
                        languageGate = LanguageGate(
                            primaryLanguage = selected.value,
                            isMixedLanguage = false,
                            confirmed = confirmed.value,
                        ),
                    )
                }
            }
        }

        // Preselected suggestion only: save is still blocked.
        composeRule.onNodeWithTag("save_track_to_library")
            .performScrollTo()
            .assertIsNotEnabled()

        composeRule.onNodeWithTag("select_language_ja").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("save_track_to_library")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { repository.persistCalls == 1 }

        assertEquals("ja", repository.lastPrimaryLanguage)
    }

    private fun sampleBundle(): TrackBundle {
        val parsed = LrcParseResult(
            lines = listOf(
                ParsedLyricLine(3_000L, "Hello", "[00:03.00]Hello", 1),
                ParsedLyricLine(5_000L, "World", "[00:05.00]World", 2),
            ),
        )
        val raw = parsed.lines.map { it.rawLine }
        return TrackBundle(
            draftId = "fixture-bundle",
            metadata = AudioMetadata("Fixture Song", "Fixture Artist", 225_000L),
            mediaLocator = TrackMediaLocator(
                uriString = "content://fixture/audio/1",
                permissionState = AudioUriPermissionState.Persisted,
            ),
            lyrics = TrackLyrics("fixture.lrc", parsed, raw),
            sourceFingerprint = TrackBundleFingerprint.calculate("content://fixture/audio/1", raw),
        )
    }

    private class RecordingRepository : TrackImportRepository {
        private val items = MutableStateFlow<List<LibraryTrack>>(emptyList())
        override val library: Flow<List<LibraryTrack>> = items.asStateFlow()
        var persistCalls = 0
            private set
        var lastPrimaryLanguage: String? = null
            private set
        var lastIsMixedLanguage = false
            private set
        var lastLineLanguages: List<String?>? = null
            private set

        override fun observeMediaHealth(trackId: Long): Flow<MediaHealthSnapshot?> = flowOf(null)

        override suspend fun refreshMediaHealth(trackId: Long): MediaHealthSnapshot? = null

        override suspend fun refreshLibraryMediaHealth(): List<MediaHealthSnapshot> = emptyList()

        override suspend fun relinkMedia(
            trackId: Long,
            draft: AudioImportDraft,
        ): TrackRelinkResult = TrackRelinkResult.TrackNotFound

        override suspend fun persist(
            bundle: TrackBundle,
            externalUuid: String?,
            primaryLanguage: String?,
            isMixedLanguage: Boolean,
            lineLanguages: List<String?>?,
        ): TrackImportResult {
            persistCalls += 1
            lastPrimaryLanguage = primaryLanguage
            lastIsMixedLanguage = isMixedLanguage
            lastLineLanguages = lineLanguages
            return TrackImportResult.Saved(trackId = 1L, externalUuid = "fixture-uuid")
        }
    }
}
