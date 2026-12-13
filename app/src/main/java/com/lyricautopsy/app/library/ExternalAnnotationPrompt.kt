package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import java.util.Locale

/** Ticket 14: the two scopes of the external annotation prompt. */
enum class ExternalAnnotationScope {
    ALL,
    TARGETED,
}

/** Song information that may leave the app. Never contains a file locator. */
data class ExternalAnnotationSong(
    val title: String,
    val artist: String? = null,
    val durationMs: Long? = null,
)

/**
 * One selectable target. [line] is the one-based number in the generated prompt,
 * never a source-file or metadata row number. [text] is an exact excerpt of the
 * original line, including sung form and case. Repeated identical excerpts keep
 * distinct [utf16Start] values, so the same chip is never silently bound to its
 * first occurrence.
 */
data class ExternalTarget(
    val line: Int,
    val text: String,
    val utf16Start: Int,
    val utf16End: Int,
    val occurrenceId: Long? = null,
    val occurrenceInLine: Int = 1,
    val occurrencesInLine: Int = 1,
) {
    val stableId: String get() = "$line:$utf16Start:$utf16End"

    val chipLabel: String
        get() = if (occurrencesInLine > 1) {
            "第 $line 句 · $text ($occurrenceInLine/$occurrencesInLine)"
        } else {
            "第 $line 句 · $text"
        }

    val promptLabel: String
        get() = "第 $line 句（本句第 $occurrenceInLine 处/共 $occurrencesInLine 处）「$text」"
}

private const val ANNOTATION_CONTRACT =
    "{\"version\":1,\"segments\":[{\"line\":1,\"text\":\"train\"," +
        "\"startMs\":820,\"endMs\":1340,\"estimated\":false}]}"

/**
 * Builds chips from occurrence positions in the displayed original lyric.
 *
 * Occurrences supply the lexeme-backed positions. Any remaining whitespace-
 * separated words stay selectable so an unlisted particle or an untimed song is
 * still usable. Translation and metadata never enter this function: it receives
 * only original [LyricLineEntity] rows.
 */
internal fun buildExternalAnnotationTargets(
    lines: List<LyricLineEntity>,
    lexemes: List<LineLexeme> = emptyList(),
): List<ExternalTarget> {
    val ordered = lines.sortedBy { it.lineOrder }
    val occurrencesByLine = lexemes.groupBy { it.lyricLineId }
    return ordered.flatMapIndexed { index, line ->
        val occurrences = occurrencesByLine[line.lyricLineId].orEmpty().map { lexeme ->
            PracticeWordOccurrence(
                occurrenceId = lexeme.occurrenceId,
                utf16Start = lexeme.utf16Start,
                utf16End = lexeme.utf16End,
                surface = lexeme.surface,
            )
        }
        val tokens = tokenizePracticeWords(line.normalizedText, occurrences).tokens
        val totals = tokens.groupingBy { it.text }.eachCount()
        val seen = mutableMapOf<String, Int>()
        tokens.map { token ->
            val ordinal = (seen[token.text] ?: 0) + 1
            seen[token.text] = ordinal
            ExternalTarget(
                line = index + 1,
                text = line.normalizedText.substring(token.utf16Start, token.utf16End),
                utf16Start = token.utf16Start,
                utf16End = token.utf16End,
                occurrenceId = token.occurrenceId,
                occurrenceInLine = ordinal,
                occurrencesInLine = totals[token.text] ?: 1,
            )
        }
    }
}

/**
 * Generates one clipboard payload. The instruction and JSON contract are shared
 * by both buttons; only the song-information and numbered-original-lyrics block
 * is added by 连同歌词复制.
 */
internal fun buildExternalAnnotationPrompt(
    scope: ExternalAnnotationScope,
    song: ExternalAnnotationSong,
    lines: List<LyricLineEntity>,
    targets: List<ExternalTarget>,
    includeLyrics: Boolean,
): String {
    if (scope == ExternalAnnotationScope.TARGETED && targets.isEmpty()) {
        throw IllegalArgumentException("Targeted annotations require at least one selection")
    }
    val ordered = lines.sortedBy { it.lineOrder }
    val request = when (scope) {
        ExternalAnnotationScope.ALL ->
            "请结合我提供的英语歌词与可用的录音，按实际演唱定位每一句中每个有意义的词或短语。"
        ExternalAnnotationScope.TARGETED ->
            "请结合我提供的英语歌词与可用的录音，按实际演唱定位这些词或短语：" +
                targets.joinToString("、") { it.promptLabel } + "。"
    }
    val basic = """
        $request
        text 必须是原句中的精确节选，保留演唱词形和大小写；同一词重复出现时用 line 与上下文区分，不要一律绑定第一处。
        编号从 1 开始，与原句顺序一致，不采用源文件的行号、元数据行或翻译行。
        起止时间使用从录音开头算起的整数毫秒，起点包含、终点不包含。
        没有音频或逐词时间时，或边界精度不确定时，标记 estimated 为 true；estimated 字段可省略，但不得声称未经验证的时间已核实。
        仅输出以下结构的 JSON；示例数值不作为标注依据：
        $ANNOTATION_CONTRACT
    """.trimIndent()
    if (!includeLyrics) return basic
    val songLine = buildList {
        add(song.title)
        song.artist?.takeIf { it.isNotBlank() }?.let { add(it) }
        song.durationMs?.takeIf { it >= 0L }?.let { add(formatExternalClock(it)) }
    }.joinToString(" · ")
    val numbered = ordered.mapIndexed { index, line ->
        val timing = if (line.validityState == LyricLineValidityState.VALID.storageKey &&
            line.startTimeMs >= 0L && line.endTimeMs > line.startTimeMs
        ) {
            "[${formatExternalTime(line.startTimeMs)} – ${formatExternalTime(line.endTimeMs)}]"
        } else {
            "[时间不可用]"
        }
        "${index + 1}. $timing ${line.normalizedText}"
    }
    return basic + "\n\n" + songLine + "\n" + numbered.joinToString("\n")
}

private fun formatExternalTime(valueMs: Long): String {
    val totalSeconds = valueMs / 1_000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%02d:%02d.%03d".format(Locale.ROOT, minutes, seconds, valueMs % 1_000L)
}

private fun formatExternalClock(valueMs: Long): String {
    val totalSeconds = valueMs / 1_000L
    return "%02d:%02d".format(Locale.ROOT, totalSeconds / 60L, totalSeconds % 60L)
}
