package com.lyricautopsy.app.vocabulary

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.room.Room
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.VocabularyManagementScreen
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.VocabularyGroupEntity
import com.lyricautopsy.app.fileimport.ImportFileKind
import com.lyricautopsy.app.fileimport.ImportRoutePreferences
import com.lyricautopsy.app.fileimport.InMemoryImportRoutePreferencesStore
import com.lyricautopsy.app.fileimport.PickerRoute
import com.lyricautopsy.app.fileimport.PickerRouteHandler
import com.lyricautopsy.app.fileimport.PickerRouteResolver
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val READ_GRANT = Intent.FLAG_GRANT_READ_URI_PERMISSION
private const val NO_GRANT = 0

@RunWith(AndroidJUnit4::class)
class VocabularyImportUiDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private var database: LyricAutopsyDatabase? = null

    @After
    fun tearDown() {
        database?.let { runCatching { it.close() } }
        database = null
    }

    private class ControlledVocabularyRegistry : ActivityResultRegistry() {
        val results = ArrayDeque<VocabularySelectionResult?>()
        private var pending: ((VocabularySelectionResult?) -> Unit)? = null
        var systemLaunches = 0
            private set
        var otherAppLaunches = 0
            private set
        var throwOnLaunch = false

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            if (throwOnLaunch) error("fixture vocabulary picker launch failure")
            @Suppress("UNCHECKED_CAST")
            val deliver: (VocabularySelectionResult?) -> Unit = { value ->
                dispatchResult(requestCode, value as O)
            }
            when (contract) {
                is OpenVocabularyDocument -> systemLaunches += 1
                is GetContentVocabularyDocument -> otherAppLaunches += 1
                else -> error("Unexpected vocabulary picker contract: $contract")
            }
            if (results.isNotEmpty()) {
                deliver(results.removeFirst())
            } else {
                pending = deliver
            }
        }

        fun deliverPending(result: VocabularySelectionResult?) {
            val deliver = pending
            pending = null
            deliver?.invoke(result)
        }
    }

    private class TestRegistryOwner(
        override val activityResultRegistry: ActivityResultRegistry,
    ) : ActivityResultRegistryOwner

    private sealed interface FixturePayload {
        data class Bytes(val value: ByteArray) : FixturePayload
        data class Failure(val error: RuntimeException) : FixturePayload
    }

    private class FakeVocabularyEnvironment(
        private val entries: Map<String, Pair<String, FixturePayload>>,
    ) : VocabularyImportEnvironment {
        override fun resolveDisplayName(uriString: String): String =
            entries[uriString]?.first ?: uriString.substringAfterLast('/')

        override fun readBytes(uriString: String): ByteArray =
            when (val payload = entries[uriString]?.second) {
                is FixturePayload.Bytes -> payload.value
                is FixturePayload.Failure -> throw payload.error
                null -> throw VocabularyReadException(
                    "无法打开所选词库文件，请检查文件是否存在或重新选择。",
                )
            }
    }

    private class FakeVocabularyRouteResolver(
        private val vocabularyLabel: String? = "MT 管理器",
    ) : PickerRouteResolver {
        override fun otherAppHandler(kind: ImportFileKind): PickerRouteHandler? {
            if (kind != ImportFileKind.VOCABULARY || vocabularyLabel == null) return null
            return PickerRouteHandler(
                packageName = "com.example.filemanager",
                activityName = "com.example.filemanager.PickActivity",
                label = vocabularyLabel,
            )
        }
    }

    private fun textEntry(uri: String, name: String, text: String): Pair<String, Pair<String, FixturePayload>> =
        uri to (name to FixturePayload.Bytes(text.toByteArray(Charsets.UTF_8)))

    private fun bytesEntry(uri: String, name: String, bytes: ByteArray): Pair<String, Pair<String, FixturePayload>> =
        uri to (name to FixturePayload.Bytes(bytes))

    private fun failureEntry(
        uri: String,
        name: String,
        error: RuntimeException,
    ): Pair<String, Pair<String, FixturePayload>> =
        uri to (name to FixturePayload.Failure(error))

    private fun selection(uri: String, flags: Int = READ_GRANT) =
        VocabularySelectionResult(uri, flags)

    private fun waitForTag(tag: String, timeoutMillis: Long = 10_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForTagGone(tag: String, timeoutMillis: Long = 10_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitForText(text: String, timeoutMillis: Long = 10_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodes(hasText(text, substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun renderImportScreen(
        environment: FakeVocabularyEnvironment,
        registry: ControlledVocabularyRegistry = ControlledVocabularyRegistry(),
        routeStore: InMemoryImportRoutePreferencesStore = InMemoryImportRoutePreferencesStore(),
        resolver: FakeVocabularyRouteResolver = FakeVocabularyRouteResolver(),
        initialLanguage: SupportedLanguage = SupportedLanguage.ENGLISH,
        onBack: () -> Unit = {},
    ) {
        val interactor = VocabularyImportInteractor(environment)
        composeRule.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides TestRegistryOwner(registry),
            ) {
                LyricAutopsyTheme {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        VocabularyImportScreen(
                            interactor = interactor,
                            initialLanguage = initialLanguage,
                            onBack = onBack,
                            importRoutePreferencesStore = routeStore,
                            pickerRouteResolver = resolver,
                            registryProvider = { registry },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun mapColumn(columnKey: String, index: Int) {
        composeRule.onNodeWithTag("map_$columnKey").performScrollTo().performClick()
        waitForTag("map_${columnKey}_col_$index")
        composeRule.onNodeWithTag("map_${columnKey}_col_$index").performClick()
        composeRule.waitForIdle()
    }

    private fun clearColumn(columnKey: String) {
        composeRule.onNodeWithTag("map_$columnKey").performScrollTo().performClick()
        waitForTag("map_${columnKey}_none")
        composeRule.onNodeWithTag("map_${columnKey}_none").performClick()
        composeRule.waitForIdle()
    }

    private val commuteCsv = "\uFEFFheadword,meaning,ipa\r\n" +
        "happy,高兴,/ˈhæpi/\r\n" +
        "\"line\nbreak\",多行,/laɪn/\r\n" +
        ",缺少,/mɪs/\r\n" +
        "rain,雨,/reɪn/\r\n"

    @Test
    fun chooseFilePreviewsBomQuotedMultilineAndSwitchesDelimiterMappingAndFile() {
        val registry = ControlledVocabularyRegistry()
        val routeStore = InMemoryImportRoutePreferencesStore()
        val environment = FakeVocabularyEnvironment(
            mapOf(
                textEntry(
                    "content://fixture/vocab/commute",
                    "commute.csv",
                    commuteCsv,
                ),
                textEntry(
                    "content://fixture/vocab/extra",
                    "extra.tsv",
                    "headword\tgroup\nhappy\tCET-4\nrain\tCET-4\n",
                ),
            ).toMap(),
        )
        renderImportScreen(environment, registry, routeStore)

        composeRule.onNodeWithTag("vocabulary_import_title").assertTextContains("导入预览", substring = true)
        composeRule.onNodeWithTag("vocabulary_choose_hint").assertIsDisplayed()
        composeRule.onNodeWithTag("select_vocabulary_file").assertIsDisplayed()
        composeRule.onNodeWithTag("picker_source_hint").assertTextContains("通过系统选择器打开", substring = true)

        registry.results.addLast(selection("content://fixture/vocab/commute"))
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        waitForTag("vocabulary_file_name")
        composeRule.onNodeWithTag("vocabulary_file_name").assertTextContains("commute.csv", substring = true)
        composeRule.onNodeWithTag("vocabulary_file_meta").assertTextContains("UTF-8", substring = true)
        waitForTag("vocabulary_configure_title")

        // No column mapping yet: every row is rejected and the mapping blocks.
        composeRule.onNodeWithTag("vocabulary_valid_count").assertTextContains("有效：0 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_rejected_count").assertTextContains("错误：4 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_blocker_HEADWORD_COLUMN_MISSING")
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_blocker_NO_VALID_ROWS")
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_import_confirm").assertIsNotEnabled()
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").assertDoesNotExist()

        mapColumn("headword", 0)
        waitForText("有效：3 行")
        composeRule.onNodeWithTag("vocabulary_rejected_count").assertTextContains("错误：1 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_distinct_heads").assertTextContains("不同词头：3 个", substring = true)
        // Multiline record starts on source row 3; the next row keeps line 5.
        composeRule.onNodeWithTag("vocabulary_preview_row_3").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_preview_row_5").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("第 5 行 · 错误", substring = true)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_preview_reason_5")
            .performScrollTo().assertTextContains("缺少词头", substring = true)
        composeRule.onNodeWithTag("vocabulary_preview_header").assertTextContains("headword", substring = true)
        mapColumn("meaning", 1)
        mapColumn("ipa", 2)
        composeRule.onNodeWithTag("vocabulary_import_confirm").assertIsNotEnabled()

        // Acknowledgment is available once errors exist and resets on remap.
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo().assertIsOff()
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performClick()
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").assertIsOn()
        composeRule.onNodeWithTag("vocabulary_delimiter_tsv").performScrollTo().performClick()
        // The quoted comma no longer fits the TSV delimiter: the preview
        // recomputes to a parse failure and hides the row results.
        waitForTag("vocabulary_parse_error")
        composeRule.onNodeWithTag("vocabulary_parse_error")
            .assertTextContains("引号", substring = true)
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").assertDoesNotExist()
        composeRule.onNodeWithTag("vocabulary_import_confirm").assertIsNotEnabled()

        // Restoring CSV recomputes the preview and keeps acknowledgment reset.
        composeRule.onNodeWithTag("vocabulary_delimiter_csv").performScrollTo().performClick()
        waitForText("有效：3 行")
        composeRule.onNodeWithTag("vocabulary_rejected_count").assertTextContains("错误：1 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo().assertExists()
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").assertIsOff()

        // Change file recomputes the preview and shows the new name.
        registry.results.addLast(selection("content://fixture/vocab/extra"))
        composeRule.onNodeWithTag("change_vocabulary_file").performScrollTo().performClick()
        waitForText("extra.tsv")
        composeRule.onNodeWithTag("vocabulary_file_name").assertTextContains("extra.tsv", substring = true)
        waitForText("有效：2 行")
        composeRule.onNodeWithTag("vocabulary_blocker_COLUMN_MAPPING_INVALID").assertExists()
        clearColumn("ipa")
        composeRule.onNodeWithTag("vocabulary_delimiter_tsv").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vocabulary_blocker_COLUMN_MAPPING_INVALID").assertDoesNotExist()
        composeRule.onNodeWithTag("vocabulary_valid_count").assertTextContains("有效：2 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_preview_row_2").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_import_confirm").assertIsNotEnabled()
        composeRule.onNodeWithTag("vocabulary_import_readonly").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun bothPickerRoutesAreUsedAndRouteMemoryChangesOnlyAfterSuccess() {
        val registry = ControlledVocabularyRegistry()
        val routeStore = InMemoryImportRoutePreferencesStore()
        val environment = FakeVocabularyEnvironment(
            mapOf(
                textEntry(
                    "content://fixture/vocab/other",
                    "other.csv",
                    "headword\nsaw\n",
                ),
                textEntry(
                    "content://fixture/vocab/system",
                    "system.csv",
                    "headword\nrain\n",
                ),
            ).toMap(),
        )
        renderImportScreen(environment, registry, routeStore)

        composeRule.onNodeWithTag("select_vocabulary_route").performClick()
        waitForTag("route_sheet_title")
        composeRule.onNodeWithTag("route_sheet_title").assertTextContains("选择词库文件的方式", substring = true)
        composeRule.onNodeWithTag("route_option_system").assertIsDisplayed()
        composeRule.onNodeWithTag("route_option_other_app").assertIsDisplayed()
        registry.results.addLast(selection("content://fixture/vocab/other"))
        composeRule.onNodeWithTag("route_option_other_app").performClick()
        waitForTag("vocabulary_file_name")
        composeRule.onNodeWithTag("vocabulary_file_name").assertTextContains("other.csv", substring = true)
        assertEquals(1, registry.otherAppLaunches)
        assertEquals(0, registry.systemLaunches)
        assertEquals(PickerRoute.OTHER_APP, routeStore.preferences.value.vocabulary)
        assertEquals(PickerRoute.SYSTEM, routeStore.preferences.value.audio)
        assertEquals(PickerRoute.SYSTEM, routeStore.preferences.value.lyrics)
        composeRule.onNodeWithTag("picker_source_hint").assertTextContains("通过其他应用打开", substring = true)

        // Switching to system route and cancelling keeps the remembered route
        // and the accepted file/preview.
        composeRule.onNodeWithTag("select_vocabulary_route").performClick()
        waitForTag("route_sheet_title")
        composeRule.onNodeWithTag("route_option_system").performClick()
        assertEquals(1, registry.systemLaunches)
        composeRule.waitForIdle()
        registry.deliverPending(null)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vocabulary_file_name").assertTextContains("other.csv", substring = true)
        assertEquals(PickerRoute.OTHER_APP, routeStore.preferences.value.vocabulary)

        // A successful system selection remembers the system route.
        composeRule.onNodeWithTag("select_vocabulary_route").performClick()
        waitForTag("route_sheet_title")
        registry.results.addLast(selection("content://fixture/vocab/system"))
        composeRule.onNodeWithTag("route_option_system").performClick()
        assertEquals(2, registry.systemLaunches)
        waitForText("system.csv")
        composeRule.onNodeWithTag("vocabulary_file_name").assertTextContains("system.csv", substring = true)
        assertEquals(PickerRoute.SYSTEM, routeStore.preferences.value.vocabulary)
    }

    @Test
    fun missingOtherAppFallsBackToSystemWithNotice() {
        val registry = ControlledVocabularyRegistry()
        val routeStore = InMemoryImportRoutePreferencesStore(
            ImportRoutePreferences(vocabulary = PickerRoute.OTHER_APP),
        )
        val environment = FakeVocabularyEnvironment(
            mapOf(
                textEntry(
                    "content://fixture/vocab/fallback",
                    "fallback.csv",
                    "headword\nsaw\n",
                ),
            ).toMap(),
        )
        renderImportScreen(
            environment = environment,
            registry = registry,
            routeStore = routeStore,
            resolver = FakeVocabularyRouteResolver(vocabularyLabel = null),
        )

        composeRule.onNodeWithTag("picker_source_hint").assertTextContains("通过系统选择器打开", substring = true)
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        waitForTag("picker_route_notice")
        composeRule.onNodeWithTag("picker_route_notice")
            .assertTextContains(com.lyricautopsy.app.fileimport.NO_OTHER_APP_HANDLER_MESSAGE, substring = true)
        assertEquals(1, registry.systemLaunches)
        assertEquals(0, registry.otherAppLaunches)
        // The fallback notice stays until the retry actually succeeds.
        composeRule.onNodeWithTag("vocabulary_file_name").assertDoesNotExist()
        registry.deliverPending(selection("content://fixture/vocab/fallback"))
        waitForText("fallback.csv")
        composeRule.onNodeWithTag("vocabulary_file_name").assertTextContains("fallback.csv", substring = true)
        composeRule.onNodeWithTag("picker_route_notice").assertDoesNotExist()
        assertEquals(PickerRoute.SYSTEM, routeStore.preferences.value.vocabulary)
    }

    @Test
    fun cancellationLostAccessUnreadableAndLaunchFailurePreservePreviewAndRoute() {
        val registry = ControlledVocabularyRegistry()
        val routeStore = InMemoryImportRoutePreferencesStore()
        val environment = FakeVocabularyEnvironment(
            mapOf(
                textEntry(
                    "content://fixture/vocab/valid",
                    "commute.csv",
                    "headword,meaning\nsaw,cut\nrain,雨\n",
                ),
                textEntry(
                    "content://fixture/vocab/second",
                    "second.csv",
                    "headword,meaning\nrain,雨\n",
                ),
                failureEntry(
                    "content://fixture/vocab/lost",
                    "lost.csv",
                    VocabularyReadException("没有读取该词库文件的权限，请重新选择词库文件。"),
                ),
                failureEntry(
                    "content://fixture/vocab/unreadable",
                    "away.csv",
                    VocabularyReadException("读取词库文件失败：设备已断开，请重新选择词库文件。"),
                ),
                bytesEntry(
                    "content://fixture/vocab/invalid",
                    "invalid-utf8.csv",
                    byteArrayOf(0xC3.toByte(), 0x28, 0x0A),
                ),
                bytesEntry(
                    "content://fixture/vocab/empty",
                    "empty.csv",
                    ByteArray(0),
                ),
            ).toMap(),
        )
        renderImportScreen(environment, registry, routeStore)

        // Cancelling the first picker leaves the choose stage untouched.
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        assertEquals(1, registry.systemLaunches)
        composeRule.waitForIdle()
        registry.deliverPending(null)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vocabulary_file_name").assertDoesNotExist()
        composeRule.onNodeWithTag("vocabulary_load_error").assertDoesNotExist()
        assertEquals(PickerRoute.SYSTEM, routeStore.preferences.value.vocabulary)

        registry.results.addLast(selection("content://fixture/vocab/valid"))
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        waitForTag("vocabulary_file_name")
        composeRule.onNodeWithTag("vocabulary_file_name").assertTextContains("commute.csv", substring = true)
        mapColumn("headword", 0)
        mapColumn("meaning", 1)
        waitForText("有效：2 行")
        composeRule.onNodeWithTag("vocabulary_rejected_count").assertTextContains("错误：0 行", substring = true)

        // Cancel changing the file: accepted preview stays.
        composeRule.onNodeWithTag("change_vocabulary_file").performScrollTo().performClick()
        composeRule.waitForIdle()
        registry.deliverPending(null)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vocabulary_file_name").assertTextContains("commute.csv", substring = true)
        composeRule.onNodeWithTag("vocabulary_valid_count").assertTextContains("有效：2 行", substring = true)

        // Missing read grant is reported without replacing the preview.
        registry.results.addLast(selection("content://fixture/vocab/second", NO_GRANT))
        composeRule.onNodeWithTag("change_vocabulary_file").performScrollTo().performClick()
        waitForTag("vocabulary_load_error")
        waitForText("读取权限")
        composeRule.onNodeWithTag("vocabulary_load_error").assertTextContains("读取权限", substring = true)
        composeRule.onNodeWithTag("vocabulary_file_name").assertTextContains("commute.csv", substring = true)
        composeRule.onNodeWithTag("vocabulary_valid_count").assertTextContains("有效：2 行", substring = true)

        // Lost access after the picker returns an unreadable URI.
        registry.results.addLast(selection("content://fixture/vocab/lost"))
        composeRule.onNodeWithTag("change_vocabulary_file").performScrollTo().performClick()
        waitForText("lost.csv")
        composeRule.onNodeWithTag("vocabulary_load_error").assertTextContains("权限", substring = true)
        composeRule.onNodeWithTag("vocabulary_file_name").assertTextContains("commute.csv", substring = true)

        // Unreadable / I/O failure.
        registry.results.addLast(selection("content://fixture/vocab/unreadable"))
        composeRule.onNodeWithTag("change_vocabulary_file").performScrollTo().performClick()
        waitForText("away.csv")
        composeRule.onNodeWithTag("vocabulary_load_error").assertTextContains("读取词库文件失败", substring = true)
        composeRule.onNodeWithTag("vocabulary_file_name").assertTextContains("commute.csv", substring = true)

        // Invalid UTF-8 and empty content are rejected.
        registry.results.addLast(selection("content://fixture/vocab/invalid"))
        composeRule.onNodeWithTag("change_vocabulary_file").performScrollTo().performClick()
        waitForText("invalid-utf8.csv")
        composeRule.onNodeWithTag("vocabulary_load_error").assertTextContains("UTF-8", substring = true)
        composeRule.onNodeWithTag("vocabulary_file_name").assertTextContains("commute.csv", substring = true)

        registry.results.addLast(selection("content://fixture/vocab/empty"))
        composeRule.onNodeWithTag("change_vocabulary_file").performScrollTo().performClick()
        waitForText("empty.csv")
        composeRule.onNodeWithTag("vocabulary_load_error").assertTextContains("文件为空", substring = true)
        composeRule.onNodeWithTag("vocabulary_file_name").assertTextContains("commute.csv", substring = true)

        // Picker launch failure is visible, keeps the preview, and retry works.
        registry.throwOnLaunch = true
        composeRule.onNodeWithTag("change_vocabulary_file").performScrollTo().performClick()
        waitForText("无法打开文件选择器")
        composeRule.onNodeWithTag("vocabulary_load_error").assertTextContains("无法打开文件选择器", substring = true)
        composeRule.onNodeWithTag("vocabulary_file_name").assertTextContains("commute.csv", substring = true)
        assertTrue(routeStore.preferences.value.vocabulary == PickerRoute.SYSTEM)

        registry.throwOnLaunch = false
        registry.results.addLast(selection("content://fixture/vocab/second"))
        composeRule.onNodeWithTag("vocabulary_retry_select").performScrollTo().performClick()
        waitForText("second.csv")
        composeRule.onNodeWithTag("vocabulary_file_name").assertTextContains("second.csv", substring = true)
        composeRule.onNodeWithTag("vocabulary_load_error").assertDoesNotExist()
        composeRule.onNodeWithTag("vocabulary_valid_count").assertTextContains("有效：1 行", substring = true)
    }

    @Test
    fun mappingUsesDefaultLanguageDestinationAndErrorAcknowledgmentReset() {
        val registry = ControlledVocabularyRegistry()
        val environment = FakeVocabularyEnvironment(
            mapOf(
                textEntry(
                    "content://fixture/vocab/files",
                    "files.csv",
                    "headword,language,meaning,ipa,kana,group\n" +
                        "happy,en,高兴,/ˈhæpi/,,CET-4\n" +
                        "走る,ja,跑,/run/,,N5\n" +
                        "badlang,fr,坏,,,,CET-4\n" +
                        "こころ,ja,心,,こころ,\n",
                ),
            ).toMap(),
        )
        renderImportScreen(environment, registry)

        registry.results.addLast(selection("content://fixture/vocab/files"))
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        waitForTag("vocabulary_file_name")
        listOf(
            "headword" to 0,
            "language" to 1,
            "meaning" to 2,
            "ipa" to 3,
            "kana" to 4,
            "group" to 5,
        ).forEach { (column, index) -> mapColumn(column, index) }

        // Dictionary only: compatible rows valid, incompatible pronunciation and
        // bad explicit language rejected with row-specific reasons.
        composeRule.onNodeWithTag("vocabulary_valid_count").assertTextContains("有效：2 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_rejected_count").assertTextContains("错误：2 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_preview_reason_3").performScrollTo()
            .assertTextContains("读音不兼容", substring = true)
        composeRule.onNodeWithTag("vocabulary_preview_reason_4").assertTextContains("不支持的语言：fr", substring = true)
        composeRule.onNodeWithTag("vocabulary_preview_row_2").performScrollTo().assertIsDisplayed()

        // Toggling membership makes the blank group cell an error until a
        // destination is offered; the earlier acknowledgment resets.
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo().assertIsOff()
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performClick()
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").assertIsOn()
        composeRule.onNodeWithTag("use_membership").performScrollTo().performClick()
        waitForText("有效：1 行")
        composeRule.onNodeWithTag("vocabulary_rejected_count").assertTextContains("错误：3 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_preview_reason_5").performScrollTo()
            .assertTextContains("缺少分组", substring = true)
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo().assertIsOff()

        // Preset destination fills the blank group cell; changing destination
        // invalidates the acknowledgment again.
        composeRule.onNodeWithTag("destination_preset_CET-4").performScrollTo().performClick()
        waitForText("有效：2 行")
        composeRule.onNodeWithTag("vocabulary_rejected_count").assertTextContains("错误：2 行", substring = true)
        composeRule.onNodeWithTag("destination_preset_CET-4").assertIsSelected()
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo().assertIsOff()
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performClick()
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").assertIsOn()
        composeRule.onNodeWithTag("destination_preset_CET-6").performScrollTo().performClick()
        composeRule.onNodeWithTag("destination_preset_CET-6").assertIsSelected()
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo().assertIsOff()

        // Custom destination text also recomputes and resets acknowledgment.
        composeRule.onNodeWithTag("destination_group_input").performScrollTo()
            .performTextReplacement("  Daily   Words ")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("destination_group_input").assertTextContains("Daily", substring = true)
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo().assertIsOff()

        // No use selected blocks the preview.
        composeRule.onNodeWithTag("use_dictionary").performScrollTo().performClick()
        composeRule.onNodeWithTag("use_membership").performScrollTo().performClick()
        waitForTag("vocabulary_blocker_NO_USE")
        composeRule.onNodeWithTag("vocabulary_blocker_NO_USE")
            .assertTextContains("请至少选择参考词典或分组词表", substring = true)
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").assertDoesNotExist()

        // Re-enabling dictionary and clearing Headword mapping blocks again.
        composeRule.onNodeWithTag("use_dictionary").performScrollTo().performClick()
        composeRule.waitForIdle()
        clearColumn("headword")
        waitForTag("vocabulary_blocker_HEADWORD_COLUMN_MISSING")
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun defaultLanguageFillsOnlyMissingLanguageAndRecomputesDistinctHeads() {
        val registry = ControlledVocabularyRegistry()
        val environment = FakeVocabularyEnvironment(
            mapOf(
                textEntry(
                    "content://fixture/vocab/languages",
                    "languages.csv",
                    "headword,language\nsaw,\nsaw,ja\n",
                ),
            ).toMap(),
        )
        renderImportScreen(environment, registry)

        registry.results.addLast(selection("content://fixture/vocab/languages"))
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        waitForTag("vocabulary_file_name")
        mapColumn("headword", 0)
        mapColumn("language", 1)
        composeRule.onNodeWithTag("vocabulary_valid_count").assertTextContains("有效：2 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_distinct_heads").assertTextContains("不同词头：2 个", substring = true)

        composeRule.onNodeWithTag("default_language_ja").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("default_language_ja").assertIsSelected()
        composeRule.onNodeWithTag("vocabulary_valid_count").assertTextContains("有效：2 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_distinct_heads").assertTextContains("不同词头：1 个", substring = true)

        composeRule.onNodeWithTag("default_language_en").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vocabulary_distinct_heads").assertTextContains("不同词头：2 个", substring = true)
    }

    @Test
    fun managementOpensPreviewDiscardsDraftOnCancelBackAndKeepsLibraryUnchanged() {
        val db = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        database = db
        runBlocking {
            db.vocabularyDao().insertGroup(
                VocabularyGroupEntity("en", "ielts", "IELTS", selected = true),
            )
        }
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO vocabulary_entries (language, normalizedForm, displayForm, searchKey) VALUES (?, ?, ?, ?)",
            arrayOf("en", "saw", "saw", "saw"),
        )
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO vocabulary_senses (language, normalizedForm, senseOrder, partOfSpeech, meaning, ipa, reading) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
            arrayOf("en", "saw", 0, "noun", "cut", "/sɔː/", null),
        )
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO vocabulary_memberships (language, groupKey, normalizedForm) VALUES (?, ?, ?)",
            arrayOf("en", "ielts", "saw"),
        )
        val before = snapshot(db)
        val registry = ControlledVocabularyRegistry()
        val routeStore = InMemoryImportRoutePreferencesStore()
        val environment = FakeVocabularyEnvironment(
            mapOf(
                textEntry(
                    "content://fixture/vocab/commute",
                    "commute.csv",
                    "headword\nhappy\n",
                ),
            ).toMap(),
        )
        var managementBackCalls = 0
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    VocabularyManagementScreen(
                        dao = db.vocabularyDao(),
                        onBack = { managementBackCalls += 1 },
                        vocabularyImportInteractor = VocabularyImportInteractor(environment),
                        importRoutePreferencesStore = routeStore,
                        pickerRouteResolver = FakeVocabularyRouteResolver(),
                        vocabularyRegistryProvider = { registry },
                    )
                }
            }
        }
        waitForTag("open_vocabulary_import")
        composeRule.onNodeWithTag("open_vocabulary_import").assertIsDisplayed().performClick()
        waitForTag("vocabulary_import_title")
        composeRule.onNodeWithTag("vocabulary_import_title").assertTextContains("导入预览", substring = true)
        composeRule.onNodeWithTag("select_vocabulary_file").assertIsDisplayed()

        registry.results.addLast(selection("content://fixture/vocab/commute"))
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        waitForTag("vocabulary_file_name")
        composeRule.onNodeWithTag("vocabulary_file_name").assertTextContains("commute.csv", substring = true)
        mapColumn("headword", 0)
        waitForText("有效：1 行")
        assertEquals(before, snapshot(db))

        // 取消 discards the draft and returns to management unchanged.
        composeRule.onNodeWithTag("vocabulary_import_cancel").performScrollTo().performClick()
        waitForTag("open_vocabulary_import")
        waitForTagGone("vocabulary_import_title")
        composeRule.onNodeWithText("词库管理").assertIsDisplayed()
        waitForText("IELTS · 1 词")
        assertEquals(before, snapshot(db))

        // Reopening starts from a fresh draft.
        composeRule.onNodeWithTag("open_vocabulary_import").performClick()
        waitForTag("vocabulary_import_title")
        composeRule.onNodeWithTag("select_vocabulary_file").assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_file_name").assertDoesNotExist()

        // Header 返回 discards the draft too.
        registry.results.addLast(selection("content://fixture/vocab/commute"))
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        waitForTag("vocabulary_file_name")
        composeRule.onNodeWithTag("vocabulary_import_back").performClick()
        waitForTag("open_vocabulary_import")
        waitForTagGone("vocabulary_import_title")
        composeRule.onNodeWithText("词库管理").assertIsDisplayed()
        assertEquals(before, snapshot(db))

        // System Back while the preview is open returns to management first.
        composeRule.onNodeWithTag("open_vocabulary_import").performClick()
        waitForTag("vocabulary_import_title")
        registry.results.addLast(selection("content://fixture/vocab/commute"))
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        waitForTag("vocabulary_file_name")
        Espresso.pressBack()
        waitForTag("open_vocabulary_import")
        waitForTagGone("vocabulary_import_title")
        composeRule.onNodeWithText("词库管理").assertIsDisplayed()
        assertEquals(before, snapshot(db))
        assertEquals(0, managementBackCalls)
    }

    private data class LibrarySnapshot(
        val entries: Long,
        val senses: Long,
        val groups: Long,
        val memberships: Long,
        val groupRow: String,
    )

    private fun snapshot(db: LyricAutopsyDatabase): LibrarySnapshot {
        val groupSummary = runBlocking { db.vocabularyDao().observeGroups("en").first().single() }
        return LibrarySnapshot(
            entries = count(db, "vocabulary_entries"),
            senses = count(db, "vocabulary_senses"),
            groups = count(db, "vocabulary_groups"),
            memberships = count(db, "vocabulary_memberships"),
            groupRow = "${groupSummary.groupKey}:${groupSummary.displayName}:${groupSummary.selected}:${groupSummary.memberCount}",
        )
    }

    private fun count(db: LyricAutopsyDatabase, table: String): Long =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { cursor ->
            cursor.moveToFirst()
            cursor.getLong(0)
        }
}
