package com.lyricautopsy.app.library

/**
 * Coarse import phases shared by LRC parsing and library writing.
 *
 * T02.8 will expand these into a full state machine; this ticket only fixes the
 * stage vocabulary so a failure can name where it happened and offer recovery.
 */
enum class ImportStage(val displayLabel: String) {
    WAITING("等待选择文件"),
    PARSING("解析歌词"),
    WRITING("写入曲库"),
    SUCCESS("导入完成"),
}

/** UI-facing import status. [Failure] keeps the stage that failed, not a generic error. */
sealed interface ImportState {
    data object Waiting : ImportState
    data object Parsing : ImportState
    data object Writing : ImportState
    data class Success(val message: String) : ImportState
    data class Failure(
        val stage: ImportStage,
        val reason: String,
    ) : ImportState
}

/** Single source of truth for status copy shown by import UI. */
fun ImportState.statusText(): String? = when (this) {
    ImportState.Waiting -> null
    ImportState.Parsing -> "正在解析歌词..."
    ImportState.Writing -> "正在写入本机曲库..."
    is ImportState.Success -> message
    is ImportState.Failure -> "导入失败（阶段：${stage.displayLabel}）：$reason"
}
