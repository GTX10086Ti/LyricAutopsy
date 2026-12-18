package com.lyricautopsy.app.fileimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PickerRoutePolicyTest {
    private fun handler(
        packageName: String,
        activityName: String = "PickActivity",
        exported: Boolean = true,
        enabled: Boolean = true,
    ) = PickerRouteHandler(
        packageName = packageName,
        activityName = activityName,
        label = packageName,
        exported = exported,
        enabled = enabled,
    )

    @Test
    fun `installed compatible file managers are kept`() {
        val handlers = PickerRoutePolicy.otherAppHandlers(
            candidates = listOf(handler("com.example.mt"), handler("com.example.files")),
            ownPackage = "com.lyricautopsy.app",
            systemPickerPackages = setOf("com.android.documentsui"),
        )

        assertEquals(listOf("com.example.mt", "com.example.files"), handlers.map { it.packageName })
    }

    @Test
    fun `own package and platform picker are excluded`() {
        val handlers = PickerRoutePolicy.otherAppHandlers(
            candidates = listOf(
                handler("com.lyricautopsy.app"),
                handler("com.android.documentsui"),
                handler("com.google.android.documentsui"),
                handler("com.example.mt"),
            ),
            ownPackage = "com.lyricautopsy.app",
            systemPickerPackages = setOf("com.android.documentsui", "com.google.android.documentsui"),
        )

        assertEquals(listOf("com.example.mt"), handlers.map { it.packageName })
    }

    @Test
    fun `no third party handler yields empty availability`() {
        val handlers = PickerRoutePolicy.otherAppHandlers(
            candidates = listOf(handler("com.android.documentsui"), handler("com.lyricautopsy.app")),
            ownPackage = "com.lyricautopsy.app",
            systemPickerPackages = setOf("com.android.documentsui"),
        )

        assertTrue(handlers.isEmpty())
    }

    @Test
    fun `disabled non exported and duplicate handlers are filtered`() {
        val handlers = PickerRoutePolicy.otherAppHandlers(
            candidates = listOf(
                handler("com.example.disabled", activityName = "A", enabled = false),
                handler("com.example.private", activityName = "B", exported = false),
                handler("com.example.dup", activityName = "C"),
                handler("com.example.dup", activityName = "C"),
            ),
            ownPackage = "com.lyricautopsy.app",
            systemPickerPackages = emptySet(),
        )

        assertEquals(listOf("com.example.dup"), handlers.map { it.packageName })
    }
}
