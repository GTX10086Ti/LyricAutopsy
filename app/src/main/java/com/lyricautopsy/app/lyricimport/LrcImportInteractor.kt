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
        if (!hasReadGrant) {
            return LrcLoadOutcome.Failure(
                fileName = null,
                reason = "系统未授予 LRC 文件读取权限，无法读取歌词。",
            )
        }

        val fileName = try {
            environment.resolveDisplayName(uriString)
        } catch (_: RuntimeException) {
            "未知文件名"
        }

        val content = try {
            environment.readText(uriString)
        } catch (exception: LrcReadException) {
            return LrcLoadOutcome.Failure(fileName, exception.message ?: "无法读取 LRC 文件。")
        } catch (exception: RuntimeException) {
            return LrcLoadOutcome.Failure(
                fileName,
                "无法读取 LRC 文件：${exception.message ?: "未知错误"}",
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
                reason = outcome.failure.describe(),
            )
        }
    }
}
