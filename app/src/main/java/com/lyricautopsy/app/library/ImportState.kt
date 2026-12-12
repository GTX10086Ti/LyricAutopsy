package com.lyricautopsy.app.library

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver

/**
 * Coarse import phases shared by LRC parsing and library writing.
 *
 * The user-facing pipeline stages and stage associated with a failure.
 */
enum class ImportStage(val displayLabel: String) {
    WAITING("等待选择文件"),
    AUDIO("选择音频"),
    PARSING("解析歌词"),
    LYRICS("解析歌词"),
    LANGUAGE("确认语言"),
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

val ImportStateSaver: Saver<ImportState, Any> = listSaver<ImportState, Any>(
    save = { state ->
        when (state) {
            ImportState.Waiting -> listOf("waiting")
            ImportState.ValidatingAudio -> listOf("validating_audio")
            ImportState.AudioChosen -> listOf("audio_chosen")
            ImportState.Parsing -> listOf("parsing")
            ImportState.LyricsParsed -> listOf("lyrics_parsed")
            ImportState.LanguageConfirmed -> listOf("language_confirmed")
            ImportState.Writing -> listOf("writing")
            ImportState.Interrupted -> listOf("interrupted")
            is ImportState.Success -> listOf(
                "success",
                state.message,
                state.trackId?.toString().orEmpty(),
            )
            is ImportState.ActionSuccess -> listOf("action_success", state.message)
            is ImportState.Failure -> listOf(
                "failure", state.stage.name, state.reason, state.recovery.name,
            )
        }
    },
    restore = { saved ->
        when (saved.firstOrNull()?.toString()) {
            "waiting" -> ImportState.Waiting
            "validating_audio" -> ImportState.Waiting
            "audio_chosen" -> ImportState.AudioChosen
            "parsing", "lyrics_parsed", "language_confirmed" -> ImportState.AudioChosen
            "writing", "interrupted" -> ImportState.Interrupted
            "success" -> ImportState.Success(
                message = saved.getOrElse(1) { "歌曲已保存到本机曲库。" }.toString(),
                trackId = saved.getOrNull(2)?.toString()?.toLongOrNull(),
            )
            "action_success" -> ImportState.ActionSuccess(saved.getOrElse(1) { "操作已完成。" }.toString())
            "failure" -> ImportState.Failure(
                ImportStage.valueOf(saved[1].toString()),
                saved[2].toString(),
                ImportRecoveryAction.valueOf(saved[3].toString()),
            )
            else -> ImportState.Waiting
        }
    },
)

/** UI-facing import status. [Failure] keeps the stage that failed, not a generic error. */
sealed interface ImportState {
    data object Waiting : ImportState
    data object ValidatingAudio : ImportState
    data object AudioChosen : ImportState
    data object Parsing : ImportState
    data object LyricsParsed : ImportState
    data object LanguageConfirmed : ImportState
    data object Writing : ImportState
    data object Interrupted : ImportState
    data class Success(val message: String, val trackId: Long? = null) : ImportState
    data class ActionSuccess(val message: String) : ImportState
    data class Failure(
        val stage: ImportStage,
        val reason: String,
        val recovery: ImportRecoveryAction = ImportRecoveryAction.RESELECT_FILES,
    ) : ImportState
}

/** Single source of truth for status copy shown by import UI. */
fun ImportState.statusText(): String? = when (this) {
    ImportState.Waiting -> null
    ImportState.ValidatingAudio -> "正在检查所选音频..."
    ImportState.AudioChosen -> "已选择音频，等待选择歌词。"
    ImportState.Parsing -> "正在解析歌词..."
    ImportState.LyricsParsed -> "歌词已解析，等待确认语言。"
    ImportState.LanguageConfirmed -> "语言已确认，可以保存歌曲。"
    ImportState.Writing -> "正在写入本机曲库..."
    ImportState.Interrupted -> "上次写入已中断，请重新选择文件后继续。"
    is ImportState.Success -> message
    is ImportState.ActionSuccess -> message
    is ImportState.Failure -> "导入失败（阶段：${stage.displayLabel}）：$reason"
}

/** Stage of the current state; a failure keeps the stage where it happened. */
val ImportState.currentStage: ImportStage
    get() = when (this) {
        ImportState.Waiting -> ImportStage.WAITING
        ImportState.ValidatingAudio -> ImportStage.AUDIO
        ImportState.AudioChosen -> ImportStage.AUDIO
        ImportState.Parsing -> ImportStage.PARSING
        ImportState.LyricsParsed -> ImportStage.LYRICS
        ImportState.LanguageConfirmed -> ImportStage.LANGUAGE
        ImportState.Writing -> ImportStage.WRITING
        ImportState.Interrupted -> ImportStage.WRITING
        is ImportState.Success -> ImportStage.SUCCESS
        is ImportState.ActionSuccess -> ImportStage.SUCCESS
        is ImportState.Failure -> this.stage
    }

/** Stable test tag for every visible state. */
fun ImportState.stateTag(): String = when (this) {
    ImportState.Waiting -> "import_state_waiting"
    ImportState.ValidatingAudio -> "import_state_validating_audio"
    ImportState.AudioChosen -> "import_state_audio_chosen"
    ImportState.Parsing -> "import_state_parsing"
    ImportState.LyricsParsed -> "import_state_lyrics_parsed"
    ImportState.LanguageConfirmed -> "import_state_language_confirmed"
    ImportState.Writing -> "import_state_writing"
    ImportState.Interrupted -> "import_state_interrupted"
    is ImportState.Success -> "import_state_success"
    is ImportState.ActionSuccess -> "import_state_action_success"
    is ImportState.Failure -> "import_state_failure"
}

/** Human-readable phase label; states never rely on color alone. */
fun ImportState.stateLabel(): String = when (this) {
    ImportState.Waiting -> "等待中 · 等待选择文件"
    ImportState.ValidatingAudio -> "进行中 · 检查音频"
    ImportState.AudioChosen -> "进行中 · 已选择音频"
    ImportState.Parsing -> "进行中 · 解析歌词"
    ImportState.LyricsParsed -> "进行中 · 歌词已解析"
    ImportState.LanguageConfirmed -> "进行中 · 语言已确认"
    ImportState.Writing -> "进行中 · 写入曲库"
    ImportState.Interrupted -> "已中断 · 写入歌曲"
    is ImportState.Success -> "已完成 · 导入完成"
    is ImportState.ActionSuccess -> "已完成 · 操作完成"
    is ImportState.Failure -> "失败 · ${stage.displayLabel}"
}

/** Visible progress so a running import is never a silent operation. */
fun ImportState.progressText(): String = when (this) {
    ImportState.Waiting -> "等待选择音频文件"
    ImportState.ValidatingAudio -> "正在检查所选音频内容"
    ImportState.AudioChosen -> "已选择音频，下一步：选择定时歌词"
    ImportState.Parsing -> "正在解析定时歌词"
    ImportState.LyricsParsed -> "歌词已解析，等待确认歌曲语言"
    ImportState.LanguageConfirmed -> "语言已确认，可以保存歌曲"
    ImportState.Writing -> "正在保存歌曲"
    ImportState.Interrupted -> "写入中断，可重新选择文件"
    is ImportState.Success -> "歌曲已保存"
    is ImportState.ActionSuccess -> message
    is ImportState.Failure -> "导入失败（${stage.displayLabel}）：$reason"
}

/** Cancellation is offered while an import can still be stopped. */
fun ImportState.canCancel(): Boolean = when (this) {
    ImportState.Waiting, ImportState.ValidatingAudio, ImportState.AudioChosen, ImportState.Parsing,
    ImportState.LyricsParsed, ImportState.LanguageConfirmed, ImportState.Writing -> true
    ImportState.Interrupted, is ImportState.Success, is ImportState.ActionSuccess, is ImportState.Failure -> false
}

fun ImportState.isImportOperationInFlight(): Boolean = when (this) {
    ImportState.ValidatingAudio, ImportState.Parsing, ImportState.Writing -> true
    else -> false
}

/** An error always names its stage and an explicit next action. */
fun ImportState.nextActionText(): String? = when (this) {
    ImportState.Interrupted -> "下一步：重新选择文件。保存状态无法恢复，请先确认曲库中是否已有这首歌曲。"
    is ImportState.Failure -> "下一步：${recovery.displayLabel}。${recovery.hint}"
    else -> null
}
