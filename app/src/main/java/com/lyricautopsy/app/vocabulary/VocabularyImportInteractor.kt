package com.lyricautopsy.app.vocabulary

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import javax.inject.Inject

/** Android-independent boundary for resolving and reading a chosen vocabulary file. */
interface VocabularyImportEnvironment {
    fun resolveDisplayName(uriString: String): String
    fun readBytes(uriString: String): ByteArray
}

class VocabularyReadException(message: String) : RuntimeException(message)

/** Result of reading the file once during the picker grant, before any preview. */
sealed interface VocabularyLoadOutcome {
    data class Success(
        val fileName: String,
        val rawText: String,
    ) : VocabularyLoadOutcome

    data class Failure(
        val fileName: String?,
        val reason: String,
    ) : VocabularyLoadOutcome
}

/**
 * Reads a selected CSV/TSV document strictly as UTF-8 and keeps the text in
 * memory for preview. It deliberately has no repository or DAO dependency:
 * choosing, changing or cancelling a file can never write to the library.
 */
class VocabularyImportInteractor @Inject constructor(
    private val environment: VocabularyImportEnvironment,
) {
    fun load(uriString: String, hasReadGrant: Boolean): VocabularyLoadOutcome {
        val fileName = try {
            environment.resolveDisplayName(uriString)
        } catch (_: RuntimeException) {
            "未知文件名"
        }
        if (!hasReadGrant) {
            return VocabularyLoadOutcome.Failure(
                fileName = fileName,
                reason = "系统未授予读取权限，请重新选择词库文件。",
            )
        }
        val bytes = try {
            environment.readBytes(uriString)
        } catch (exception: VocabularyReadException) {
            return VocabularyLoadOutcome.Failure(
                fileName = fileName,
                reason = exception.message ?: "无法读取所选词库文件，请检查文件权限或重新选择。",
            )
        } catch (exception: RuntimeException) {
            val detail = exception.message?.takeIf { it.isNotBlank() }
            return VocabularyLoadOutcome.Failure(
                fileName = fileName,
                reason = if (detail != null) {
                    "无法读取词库文件：$detail，请重新选择词库文件。"
                } else {
                    "无法读取所选词库文件，请检查文件权限或重新选择。"
                },
            )
        }
        val content = try {
            decodeStrictUtf8(bytes)
        } catch (_: CharacterCodingException) {
            return VocabularyLoadOutcome.Failure(
                fileName = fileName,
                reason = "文件不是有效的 UTF-8 文本，请重新选择 UTF-8 编码的 CSV 或 TSV 文件。",
            )
        }
        if (content.removePrefix("\uFEFF").isBlank()) {
            return VocabularyLoadOutcome.Failure(
                fileName = fileName,
                reason = "文件为空，请重新选择包含词条的 CSV 或 TSV 文件。",
            )
        }
        return VocabularyLoadOutcome.Success(fileName, content)
    }
}

private fun decodeStrictUtf8(bytes: ByteArray): String {
    val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    return decoder.decode(ByteBuffer.wrap(bytes)).toString()
}
