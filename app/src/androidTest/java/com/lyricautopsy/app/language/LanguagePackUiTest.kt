package com.lyricautopsy.app.language

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.LanguagePackCatalog
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanguagePackUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun packsShowVersionSizeLicenseAndExplicitState() {
        val packs = LanguagePackCatalog.descriptors(0L)
        composeRule.setContent {
            MaterialTheme { LanguagePackSection(packs = packs) }
        }

        composeRule.onNodeWithTag("language_pack_section").assertIsDisplayed()
        composeRule.onNodeWithTag("language_pack_en").assertIsDisplayed()
        composeRule.onNodeWithTag("language_pack_ja").assertIsDisplayed()

        // English is the built-in core pack: installed, core version, CC0 license.
        composeRule.onNodeWithTag("language_pack_en_version")
            .assert(hasText(LanguagePackCatalog.ENGLISH_CORE_VERSION, substring = true))
        composeRule.onNodeWithTag("language_pack_en_size")
            .assert(hasText("16.0 KB", substring = true))
        // The size is approximate, so it must say so next to the exact bytes.
        composeRule.onNodeWithTag("language_pack_en_size")
            .assert(hasText(LanguagePackCatalog.CORE_SIZE_NOTE, substring = true))
        composeRule.onNodeWithTag("language_pack_en_size")
            .assert(hasText(LanguagePackCatalog.ENGLISH_CORE_SIZE_BYTES.toString(), substring = true))
        composeRule.onNodeWithTag("language_pack_en_license")
            .assert(hasText("CC0-1.0", substring = true))
        composeRule.onNodeWithTag("language_pack_en_state")
            .assert(hasText("已安装", substring = true))

        // Japanese is still a placeholder: placeholder version/size and 未安装.
        composeRule.onNodeWithTag("language_pack_ja_version")
            .assert(hasText(LanguagePackCatalog.PLACEHOLDER_VERSION, substring = true))
        composeRule.onNodeWithTag("language_pack_ja_size")
            .assert(hasText(LanguagePackCatalog.JAPANESE_SIZE_BYTES.toString(), substring = true))
        composeRule.onNodeWithTag("language_pack_ja_size")
            .assert(hasText(LanguagePackCatalog.PLACEHOLDER_SIZE_NOTE, substring = true))
        composeRule.onNodeWithTag("language_pack_ja_license")
            .assert(hasText("CC-BY-SA-4.0", substring = true))
        composeRule.onNodeWithTag("language_pack_ja_state")
            .assert(hasText("未安装", substring = true))
    }

    @Test
    fun oneInstalledAndOneMissingPackAreBothStated() {
        val packs = LanguagePackCatalog.descriptors(0L)
        composeRule.setContent {
            MaterialTheme { LanguagePackSection(packs = packs) }
        }

        composeRule.onAllNodesWithText("安装状态：已安装").assertCountEquals(1)
        composeRule.onAllNodesWithText("安装状态：未安装", substring = true).assertCountEquals(1)
    }

    @Test
    fun emptyPackListShowsExplicitUninitializedStateInsteadOfLoading() {
        // An empty list means "not seeded yet or reading failed"; it must never
        // stay in an open-ended loading state.
        composeRule.setContent {
            MaterialTheme { LanguagePackSection(packs = emptyList()) }
        }

        composeRule.onNodeWithTag("language_pack_uninitialized").assertIsDisplayed()
        composeRule.onAllNodesWithText("加载中", substring = true).assertCountEquals(0)
        // The two catalog descriptors are still rendered with an explicit state.
        composeRule.onNodeWithTag("language_pack_en").assertIsDisplayed()
        composeRule.onNodeWithTag("language_pack_ja").assertIsDisplayed()
        // The bundled English pack stays installed; the missing Japanese pack is
        // the AC4 proof that a missing pack is an explicit state.
        composeRule.onNodeWithTag("language_pack_en_state")
            .assert(hasText("已安装", substring = true))
        composeRule.onNodeWithTag("language_pack_en_state")
            .assert(hasText("尚未初始化", substring = true))
        composeRule.onNodeWithTag("language_pack_ja_state")
            .assert(hasText("未安装", substring = true))
        composeRule.onNodeWithTag("language_pack_ja_state")
            .assert(hasText("尚未初始化", substring = true))
    }
}
