package com.lyricautopsy.app.fileimport

import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Records actual PackageManager resolution on the connected device/emulator.
 * The observation file distinguishes handlers present on the device; the UI
 * flow uses the same resolver with fake substitutions in ImportRouteFlowTest.
 */
@RunWith(AndroidJUnit4::class)
class PickerRouteResolverDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun recordsInstalledGetContentHandlersForBothKinds() {
        val resolver = AndroidPickerRouteResolver(context)
        val lines = mutableListOf<String>()
        lines += "package=${context.packageName}"
        listOf("audio/*", "text/*").forEach { mimeType ->
            val probe = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = mimeType
            }
            val resolved = context.packageManager.resolveActivity(
                probe,
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY,
            )?.activityInfo
            lines += "openDocumentDefault $mimeType -> ${resolved?.packageName}/${resolved?.name}"
        }
        ImportFileKind.entries.forEach { kind ->
            val handler = resolver.otherAppHandler(kind)
            val mimeType = if (kind == ImportFileKind.AUDIO) "audio/*" else "text/*"
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = mimeType
            }
            val all = context.packageManager.queryIntentActivities(
                intent,
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY,
            ).map { info ->
                val ai = info.activityInfo
                "${ai.packageName}/${ai.name}(exported=${ai.exported},enabled=${ai.enabled},label=${runCatching { info.loadLabel(context.packageManager) }.getOrNull()})"
            }
            lines += "$kind query=$mimeType handlers=$all resolvedOther=${handler?.packageName}/${handler?.label}"
            if (handler != null) {
                assertNotEquals(context.packageName, handler.packageName)
                assertTrue(handler.label.isNotBlank())
                assertTrue(handler.exported && handler.enabled)
                assertNotEquals("com.android.documentsui", handler.packageName)
                assertNotEquals("com.google.android.documentsui", handler.packageName)
            }
        }
        val text = lines.joinToString("\n")
        android.util.Log.i("Ticket03Resolver", text)
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME, "resolution.txt")
            put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(
                android.provider.MediaStore.Downloads.RELATIVE_PATH,
                "${android.os.Environment.DIRECTORY_DOWNLOADS}/lyric-ticket-03-evidence",
            )
            put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolverClient = context.contentResolver
        val uri = resolverClient.insert(
            android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            values,
        )
        if (uri != null) {
            resolverClient.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
            values.clear()
            values.put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
            resolverClient.update(uri, values, null, null)
        }
    }
}
