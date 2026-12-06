package com.lyricautopsy.app.library

/**
 * Coarse import phases shared by LRC parsing and library writing.
 *
 * T02.8 exposes every phase (including the failed phase) as a distinct UI state
 * with its own label, progress text and stage tag, so a user can always tell
 * where an import is and what to do next.
 */
enum class ImportStage(val displayLabel: String) {
    WAITING("等待选择文件"),
    PARSING("解析歌词"),
    WRITING("写入曲库"),
    SUCCESS("导入完成"),
}

/** The explicit next step offered after a recoverable failure. */
enum class ImportRecoveryAction(val displayLabel: String, val hint: String) {
    RESELECT_FILES(
        "重新选择文件",
        "请重新选择音频与 LRC 文件，重新开始导入。",
    ),
    RETRY(
        "重试导入",
        "导入草稿仍保留，可以直接重试写入曲库。",
    ),
    RELINK_AUDIO(
        "重新关联音频",
        "请在曲库中选择该曲目，重新关联音频文件。",
    ),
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
        val recovery: ImportRecoveryAction = ImportRecoveryAction.RESELECT_FILES,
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

/** Stage of the current state; a failure keeps the stage where it happened. */
val ImportState.currentStage: ImportStage
    get() = when (this) {
        ImportState.Waiting -> ImportStage.WAITING
        ImportState.Parsing -> ImportStage.PARSING
        ImportState.Writing -> ImportStage.WRITING
        is ImportState.Success -> ImportStage.SUCCESS
        is ImportState.Failure -> this.stage
    }

/** Stable test tag per state so all five states are distinguishable in UI tests. */
fun ImportState.stateTag(): String = when (this) {
    ImportState.Waiting -> "import_state_waiting"
    ImportState.Parsing -> "import_state_parsing"
    ImportState.Writing -> "import_state_writing"
    is ImportState.Success -> "import_state_success"
    is ImportState.Failure -> "import_state_failure"
}

/** Human-readable phase label; states never rely on color alone. */
fun ImportState.stateLabel(): String = when (this) {
    ImportState.Waiting -> "等待中 · 等待选择文件"
    ImportState.Parsing -> "进行中 · 解析歌词"
    ImportState.Writing -> "进行中 · 写入曲库"
    is ImportState.Success -> "已完成 · 导入完成"
    is ImportState.Failure -> "失败 · ${stage.displayLabel}"
}

/** Visible progress so a running import is never a silent operation. */
fun ImportState.progressText(): String = when (this) {
    ImportState.Waiting -> "第 1/5 阶段：等待选择文件"
    ImportState.Parsing -> "第 2/5 阶段：解析歌词"
    ImportState.Writing -> "第 3/5 阶段：写入曲库"
    is ImportState.Success -> "第 4/5 阶段：导入完成"
    is ImportState.Failure -> "第 5/5 阶段：导入失败（${stage.displayLabel}）"
}

/** Cancellation is offered while an import can still be stopped. */
fun ImportState.canCancel(): Boolean = when (this) {
    ImportState.Waiting, ImportState.Parsing, ImportState.Writing -> true
    is ImportState.Success, is ImportState.Failure -> false
}

/** An error always names its stage and an explicit next action. */
fun ImportState.nextActionText(): String? = when (this) {
    is ImportState.Failure -> "下一步：${recovery.displayLabel}。${recovery.hint}"
    else -> null
}
