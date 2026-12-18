package com.lyricautopsy.app.library

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import androidx.test.platform.app.InstrumentationRegistry
import android.graphics.Bitmap
import java.io.File
import java.io.FileOutputStream

class RelinkWarningDialogDeviceTest {
    @get:Rule val compose = createComposeRule()

    private val preview = TrackRelinkPreview(
        trackId = 3L, expectedPrimary = null, oldDurationMs = 120_000L,
        proposedDurationMs = 45_000L, proposedLocator = "content://new",
        impact = RelinkImpact(2, 1, true),
    )

    @Test fun learnerCanCancelOrAcceptShorterRecordingWarning() {
        var result = ""
        lateinit var show: androidx.compose.runtime.MutableState<Boolean>
        compose.setContent { show = remember { mutableStateOf(true) }; if (show.value) RelinkWarningDialog(preview, onCancel = { result = "cancel"; show.value = false }, onConfirm = { result = "confirm"; show.value = false }) }
        compose.onNodeWithText("更换音频").assertIsDisplayed()
        compose.waitForIdle()
        val bitmap = compose.onNode(isDialog()).captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "ticket25").apply { mkdirs() }
        FileOutputStream(File(dir, "ticket25-short-source-warning.png")).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        compose.onNodeWithText("原音频 2:00，新音频 0:45。2 行歌词、1 个精听片段可能超出时长。音频同步可能不同，不会调整已保存时间。").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        compose.runOnIdle { assertEquals("cancel", result) }
        compose.runOnIdle { show.value = true }
        compose.onNodeWithText("继续更换").performClick()
        compose.runOnIdle { assertEquals("confirm", result) }
    }
}
