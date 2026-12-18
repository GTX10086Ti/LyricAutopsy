package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity

/** Canonical permission values stored in `media_sources.permissionState`. */
const val APP_PRIVATE_PERMISSION = "APP_PRIVATE"
const val PERSISTED_PERMISSION = "PERSISTED"
const val NOT_PERSISTABLE_PERMISSION = "NOT_PERSISTABLE"
const val RELINK_REQUIRED_PERMISSION = "RELINK_REQUIRED"
const val ERROR_PERMISSION = "ERROR"

const val MEDIA_TEMPORARY_WARNING = "仅临时可读，失效后可重新关联"
const val MEDIA_UNAVAILABLE_TITLE = "音频不可用"
const val MEDIA_UNAVAILABLE_MESSAGE = "仍可浏览歌词、编辑笔记和管理练习片段。"

/**
 * Real access checks used by the single media-health decision. Android's
 * production implementation lives in `AndroidAudioImportEnvironment`; tests
 * supply deterministic fakes.
 */
interface MediaAccessProbe {
    fun hasPersistedReadPermission(uriString: String): Boolean
    fun canRead(uriString: String): Boolean = true
    fun containsAudioTrack(uriString: String): Boolean = true
    /** True only when [uriString] points inside this app's private storage. */
    fun isAppPrivateFile(uriString: String): Boolean = false
}

enum class MediaAccess {
    /** Fully usable recording (persisted grant or verified app-private restore). */
    PLAYABLE,

    /** Readable temporary access: playable, with a visible warning. */
    TEMPORARY,

    /** Playback must stay disabled with a reason; relink is offered. */
    UNAVAILABLE,
}

/**
 * One decision shared by the library, Song details, practice and review.
 * [healthState] and [detail] are what a refresh persists for this media row.
 */
data class MediaHealthDecision(
    val access: MediaAccess,
    val healthState: MediaHealthState,
    val permissionState: String,
    val detail: String? = null,
) {
    val isPlayable: Boolean get() = access != MediaAccess.UNAVAILABLE
    val isTemporary: Boolean get() = access == MediaAccess.TEMPORARY
    val isUnavailable: Boolean get() = access == MediaAccess.UNAVAILABLE
    val warning: String? get() = if (isTemporary) MEDIA_TEMPORARY_WARNING else null
    val unavailableReason: String
        get() = detail?.takeIf { it.isNotBlank() } ?: "音频不可用，请重新关联音频。"
}

fun MediaSourceEntity.toMediaHealthDecision(
    probe: MediaAccessProbe? = null,
): MediaHealthDecision = evaluateMediaHealth(
    locator = locator,
    healthState = healthState,
    permissionState = permissionState,
    permissionDetail = permissionDetail,
    probe = probe,
)

/**
 * Evaluates the single media-health decision.
 *
 * With a [probe] the decision verifies real access: a persisted grant and a
 * playable stream, readable temporary access, or an app-private restore whose
 * ownership and file access are verified without a document grant. Without a
 * probe (UI rows that observe stored state refreshed elsewhere) it maps the
 * stored health/permission fields with the same rules.
 */
fun evaluateMediaHealth(
    locator: String?,
    healthState: String?,
    permissionState: String?,
    permissionDetail: String?,
    probe: MediaAccessProbe? = null,
): MediaHealthDecision {
    val loc = locator?.trim().orEmpty()
    val rawPermission = permissionState?.trim().orEmpty()
    val permission = rawPermission.uppercase()
    val storedHealth = parseHealth(healthState)
    val storedDetail = permissionDetail?.takeIf { it.isNotBlank() }

    if (probe != null) {
        return evaluateWithProbe(
            locator = loc,
            permission = permission,
            rawPermission = rawPermission,
            storedDetail = storedDetail,
            probe = probe,
        )
    }

    return evaluateStored(
        locator = loc,
        health = storedHealth,
        permission = permission,
        rawPermission = rawPermission,
        detail = storedDetail,
    )
}

private fun evaluateWithProbe(
    locator: String,
    permission: String,
    rawPermission: String,
    storedDetail: String?,
    probe: MediaAccessProbe,
): MediaHealthDecision {
    if (locator.isEmpty()) {
        return unavailable(
            MediaHealthState.STALE_PERMISSION,
            permission.ifBlank { RELINK_REQUIRED_PERMISSION },
            "未关联音频，请重新关联音频。",
        )
    }

    val appPrivateLocator = safeProbe { probe.isAppPrivateFile(locator) }
    val legacyPersisted = rawPermission == "persisted" || permission == PERSISTED_PERMISSION
    val appPrivateRestore = permission == APP_PRIVATE_PERMISSION ||
        (legacyPersisted && appPrivateLocator)
    if (appPrivateRestore) {
        if (!appPrivateLocator) {
            return unavailable(
                MediaHealthState.ERROR,
                APP_PRIVATE_PERMISSION,
                "恢复的音频文件不属于应用私有存储，请重新关联音频。",
            )
        }
        if (!safeProbe { probe.canRead(locator) }) {
            return unavailable(
                MediaHealthState.STALE_PERMISSION,
                APP_PRIVATE_PERMISSION,
                "恢复的音频文件无法读取，请重新关联音频。",
            )
        }
        if (!safeProbe { probe.containsAudioTrack(locator) }) {
            return unavailable(
                MediaHealthState.ERROR,
                APP_PRIVATE_PERMISSION,
                "恢复的音频文件没有可播放的音频内容，请重新关联音频。",
            )
        }
        return MediaHealthDecision(
            access = MediaAccess.PLAYABLE,
            healthState = MediaHealthState.HEALTHY,
            permissionState = APP_PRIVATE_PERMISSION,
            detail = null,
        )
    }

    return when (permission) {
        PERSISTED_PERMISSION -> {
            val granted = try {
                probe.hasPersistedReadPermission(locator)
            } catch (exception: RuntimeException) {
                return unavailable(
                    MediaHealthState.ERROR,
                    PERSISTED_PERMISSION,
                    "读取权限检查失败：${exception.message ?: "未知错误"}",
                )
            }
            if (!granted) {
                return unavailable(
                    MediaHealthState.STALE_PERMISSION,
                    PERSISTED_PERMISSION,
                    "保存的读取权限已失效，请重新关联音频。",
                )
            }
            if (!safeProbe { probe.canRead(locator) }) {
                return unavailable(
                    MediaHealthState.ERROR,
                    PERSISTED_PERMISSION,
                    "无法读取音频文件，请重新关联音频。",
                )
            }
            if (!safeProbe { probe.containsAudioTrack(locator) }) {
                return unavailable(
                    MediaHealthState.ERROR,
                    PERSISTED_PERMISSION,
                    "音频文件没有可播放的音频内容，请重新关联音频。",
                )
            }
            MediaHealthDecision(
                access = MediaAccess.PLAYABLE,
                healthState = MediaHealthState.HEALTHY,
                permissionState = PERSISTED_PERMISSION,
                detail = null,
            )
        }

        NOT_PERSISTABLE_PERMISSION -> {
            if (!safeProbe { probe.canRead(locator) }) {
                return unavailable(
                    MediaHealthState.STALE_PERMISSION,
                    NOT_PERSISTABLE_PERMISSION,
                    "临时读取权限已失效，请重新关联音频。",
                )
            }
            if (!safeProbe { probe.containsAudioTrack(locator) }) {
                return unavailable(
                    MediaHealthState.ERROR,
                    NOT_PERSISTABLE_PERMISSION,
                    "音频文件没有可播放的音频内容，请重新关联音频。",
                )
            }
            MediaHealthDecision(
                access = MediaAccess.TEMPORARY,
                healthState = MediaHealthState.NOT_PERSISTABLE,
                permissionState = NOT_PERSISTABLE_PERMISSION,
                detail = null,
            )
        }

        RELINK_REQUIRED_PERMISSION -> unavailable(
            MediaHealthState.STALE_PERMISSION,
            RELINK_REQUIRED_PERMISSION,
            storedDetail ?: "迁移后需要重新关联音频",
        )

        ERROR_PERMISSION -> unavailable(
            MediaHealthState.ERROR,
            ERROR_PERMISSION,
            storedDetail ?: "本地音频读取权限为错误状态，请重新关联音频。",
        )

        else -> unavailable(
            MediaHealthState.ERROR,
            permission.ifBlank { ERROR_PERMISSION },
            storedDetail ?: "未知的读取权限状态：$rawPermission",
        )
    }
}

private fun evaluateStored(
    locator: String,
    health: MediaHealthState?,
    permission: String,
    rawPermission: String,
    detail: String?,
): MediaHealthDecision {
    val effectivePermission = permission.ifBlank {
        if (health == MediaHealthState.NOT_PERSISTABLE) NOT_PERSISTABLE_PERMISSION else rawPermission
    }
    if (permission == RELINK_REQUIRED_PERMISSION) {
        return unavailable(
            MediaHealthState.STALE_PERMISSION,
            RELINK_REQUIRED_PERMISSION,
            detail ?: "迁移后需要重新关联音频",
        )
    }
    if (permission == ERROR_PERMISSION) {
        return unavailable(
            MediaHealthState.ERROR,
            ERROR_PERMISSION,
            detail ?: "本地音频读取权限为错误状态，请重新关联音频。",
        )
    }
    when (health) {
        MediaHealthState.STALE_PERMISSION -> return unavailable(
            MediaHealthState.STALE_PERMISSION,
            effectivePermission.ifBlank { ERROR_PERMISSION },
            detail ?: staleReason(permission),
        )

        MediaHealthState.ERROR -> return unavailable(
            MediaHealthState.ERROR,
            effectivePermission.ifBlank { ERROR_PERMISSION },
            detail ?: "本地音频读取权限为错误状态，请重新关联音频。",
        )

        MediaHealthState.PENDING -> return unavailable(
            MediaHealthState.PENDING,
            effectivePermission.ifBlank { ERROR_PERMISSION },
            detail ?: "音频状态待检查，请重新关联音频。",
        )

        MediaHealthState.NOT_PERSISTABLE -> return MediaHealthDecision(
            access = MediaAccess.TEMPORARY,
            healthState = MediaHealthState.NOT_PERSISTABLE,
            permissionState = NOT_PERSISTABLE_PERMISSION,
            detail = null,
        )

        MediaHealthState.HEALTHY -> {
            if (permission == NOT_PERSISTABLE_PERMISSION) {
                return MediaHealthDecision(
                    access = MediaAccess.TEMPORARY,
                    healthState = MediaHealthState.NOT_PERSISTABLE,
                    permissionState = NOT_PERSISTABLE_PERMISSION,
                    detail = null,
                )
            }
            return MediaHealthDecision(
                access = MediaAccess.PLAYABLE,
                healthState = MediaHealthState.HEALTHY,
                permissionState = effectivePermission,
                detail = null,
            )
        }

        null -> {
            if (permission == NOT_PERSISTABLE_PERMISSION) {
                return MediaHealthDecision(
                    access = MediaAccess.TEMPORARY,
                    healthState = MediaHealthState.NOT_PERSISTABLE,
                    permissionState = NOT_PERSISTABLE_PERMISSION,
                    detail = null,
                )
            }
            if (permission == APP_PRIVATE_PERMISSION || permission == PERSISTED_PERMISSION) {
                return MediaHealthDecision(
                    access = MediaAccess.PLAYABLE,
                    healthState = MediaHealthState.HEALTHY,
                    permissionState = permission,
                    detail = null,
                )
            }
            return unavailable(
                MediaHealthState.STALE_PERMISSION,
                effectivePermission.ifBlank { RELINK_REQUIRED_PERMISSION },
                detail ?: "未关联音频，请重新关联音频。",
            )
        }
    }
}

private fun staleReason(permission: String): String = when (permission) {
    NOT_PERSISTABLE_PERMISSION -> "临时读取权限已失效，请重新关联音频。"
    APP_PRIVATE_PERMISSION -> "恢复的音频文件无法读取，请重新关联音频。"
    PERSISTED_PERMISSION -> "保存的读取权限已失效，请重新关联音频。"
    else -> "音频不可用，请重新关联音频。"
}

private fun unavailable(
    state: MediaHealthState,
    permission: String,
    reason: String,
) = MediaHealthDecision(
    access = MediaAccess.UNAVAILABLE,
    healthState = state,
    permissionState = permission,
    detail = reason,
)

private fun parseHealth(storageKey: String?): MediaHealthState? =
    MediaHealthState.entries.firstOrNull { it.storageKey == storageKey }

private inline fun safeProbe(block: () -> Boolean): Boolean = try {
    block()
} catch (_: RuntimeException) {
    false
}
