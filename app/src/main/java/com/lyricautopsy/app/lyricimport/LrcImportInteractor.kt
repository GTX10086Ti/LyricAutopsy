package com.lyricautopsy.app.lyricimport

import javax.inject.Inject

/**
 * Reads a selected LRC document and parses it for preview only. There is no
 * repository/DAO dependency here by design: preview never writes to the database.
 */
class LrcImportInteractor @Inject constructor(
    private val environment: LrcImportEnvironment,
) {
    fun load(uriString: String, hasReadGrant: Boolean): LrcLoadOutcome {
        val fileName = try {
            environment.resolveDisplayName(uriString)
        } catch (_: RuntimeException) {
            "未知文件名"
        }

        if (!hasReadGrant) {
            return LrcLoadOutcome.Failure(
                fileName = fileName,
                reason = "系统未授予读取权限，请重新选择 LRC 文件。",
            )
        }

        val content = try {
            environment.readText(uriString)
        } catch (exception: LrcReadException) {
            return LrcLoadOutcome.Failure(
                fileName,
                exception.message ?: "无法读取所选 LRC 文件，请检查文件权限或重新选择。",
            )
        } catch (exception: RuntimeException) {
            val detail = exception.message?.takeIf { it.isNotBlank() }
            return LrcLoadOutcome.Failure(
                fileName,
                if (detail != null) {
                    "无法读取 LRC 文件：$detail，请重新选择 LRC 文件。"
                } else {
                    "无法读取所选 LRC 文件，请检查文件权限或重新选择。"
                },
            )
        }

        if (content.removePrefix("\uFEFF").isBlank()) {
            return LrcLoadOutcome.Failure(
                fileName = fileName,
                reason = "文件为空，请重新选择包含带时间戳歌词的 .lrc 文件。",
            )
        }

        return when (val outcome = LrcParser.parse(content)) {
            is LrcParseOutcome.Success -> LrcLoadOutcome.Success(
                fileName = fileName,
                result = outcome.result,
                rawText = content,
            )
            is LrcParseOutcome.Failure -> LrcLoadOutcome.Failure(
                fileName = fileName,
                reason = "${outcome.failure.describe()}，请检查文件内容或重新选择 .lrc 文件。",
            )
        }
    }
}
