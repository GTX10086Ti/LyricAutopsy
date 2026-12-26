package com.lyricautopsy.app.fileimport

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import com.lyricautopsy.app.audioimport.AudioImportMimeTypes
import com.lyricautopsy.app.lyricimport.LrcMimeTypes

/** One installed activity that can answer an openable Get Content request. */
data class PickerRouteHandler(
    val packageName: String,
    val activityName: String,
    val label: String,
    val exported: Boolean = true,
    val enabled: Boolean = true,
)

/**
 * Resolves installed compatible handlers for the "other app" route. A handler
 * is discovered from Android, never hardcoded by package name.
 */
interface PickerRouteResolver {
    fun otherAppHandler(kind: ImportFileKind): PickerRouteHandler?
}

/** Shared Android plumbing that identifies the platform Open Document picker. */
object SystemPickerLookup {
    private val KNOWN_SYSTEM_PICKER_PACKAGES = setOf(
        "com.android.documentsui",
        "com.google.android.documentsui",
    )

    /** The default Open Document resolver component(s) for a MIME type. */
    fun components(context: Context, mimeType: String): List<ComponentName> {
        val packageManager = context.packageManager
        val probe = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeType
        }
        val components = mutableListOf<ComponentName>()
        runCatching {
            packageManager.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)
        }.getOrNull()?.activityInfo?.let { info ->
            components += ComponentName(info.packageName, info.name)
        }
        listOf("audio/*", "text/*").filter { it != mimeType }.forEach { other ->
            val otherProbe = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = other
            }
            runCatching {
                packageManager.resolveActivity(otherProbe, PackageManager.MATCH_DEFAULT_ONLY)
            }.getOrNull()?.activityInfo?.let { info ->
                if (info.packageName in KNOWN_SYSTEM_PICKER_PACKAGES) {
                    components += ComponentName(info.packageName, info.name)
                }
            }
        }
        return components.distinct()
    }

    fun packages(context: Context, mimeType: String): Set<String> =
        components(context, mimeType).map { it.packageName }.toSet() + KNOWN_SYSTEM_PICKER_PACKAGES
}

/** Pure filtering rules kept Android-independent for JVM tests. */
object PickerRoutePolicy {
    fun otherAppHandlers(
        candidates: List<PickerRouteHandler>,
        ownPackage: String,
        systemPickerPackages: Set<String>,
    ): List<PickerRouteHandler> = candidates
        .filter { handler ->
            handler.exported &&
                handler.enabled &&
                handler.packageName != ownPackage &&
                handler.packageName !in systemPickerPackages
        }
        .distinctBy { it.packageName to it.activityName }
}

/**
 * PackageManager-backed resolver. Queries openable Get Content activities for
 * the relevant MIME types, excludes this app and the platform document picker,
 * and keeps the remaining installed file managers.
 */
class AndroidPickerRouteResolver(
    private val context: Context,
) : PickerRouteResolver {
    override fun otherAppHandler(kind: ImportFileKind): PickerRouteHandler? {
        val packageManager = context.packageManager
        val candidates = queryHandlers(packageManager, kind)
        val systemPackages = systemPickerPackages(packageManager)
        return PickerRoutePolicy.otherAppHandlers(
            candidates = candidates,
            ownPackage = context.packageName,
            systemPickerPackages = systemPackages,
        ).firstOrNull()
    }

    private fun queryHandlers(
        packageManager: PackageManager,
        kind: ImportFileKind,
    ): List<PickerRouteHandler> {
        val types = linkedSetOf<String>()
        types += when (kind) {
            ImportFileKind.AUDIO -> "audio/*"
            ImportFileKind.LYRICS, ImportFileKind.VOCABULARY -> "text/*"
        }
        types += when (kind) {
            ImportFileKind.AUDIO -> AudioImportMimeTypes.ACCEPTED
            ImportFileKind.LYRICS -> LrcMimeTypes.ACCEPTED
            ImportFileKind.VOCABULARY -> com.lyricautopsy.app.vocabulary.VocabularyMimeTypes.ACCEPTED
        }
        val handlers = mutableListOf<PickerRouteHandler>()
        types.forEach { mimeType ->
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = mimeType
            }
            val resolved: List<ResolveInfo> = runCatching {
                packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }.getOrDefault(emptyList())
            resolved.forEach { info ->
                val activityInfo = info.activityInfo ?: return@forEach
                val label = runCatching { info.loadLabel(packageManager).toString() }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: activityInfo.packageName
                handlers += PickerRouteHandler(
                    packageName = activityInfo.packageName,
                    activityName = activityInfo.name,
                    label = label,
                    exported = activityInfo.exported,
                    enabled = activityInfo.enabled,
                )
            }
        }
        return handlers
    }

    /** Excludes the platform picker that backs Open Document; other apps stay eligible. */
    private fun systemPickerPackages(packageManager: PackageManager): Set<String> {
        val packages = mutableSetOf("com.android.documentsui", "com.google.android.documentsui")
        listOf("audio/*", "text/*").forEach { mimeType ->
            val probe = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = mimeType
            }
            runCatching {
                packageManager.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)
            }.getOrNull()?.activityInfo?.packageName?.let(packages::add)
        }
        return packages
    }
}
