package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.study.StudyScopeRow
import java.util.Locale

/**
 * Ticket 14 / Ticket 17: the four scopes of the external annotation prompt.
 *
 * [ALL] keeps the existing full-text request. [IN_SCOPE] and [UNMASTERED] use
 * the single shared study projection to target occurrence positions. [MANUAL]
 * preserves the existing manual picker, including selectable unrecognized text.
 */
enum class ExternalAnnotationScope(val label: String) {
    ALL("全部原文"),
    IN_SCOPE("当前学习范围"),
    UNMASTERED("尚未掌握"),
    MANUAL("手动选择"),
    ;

    companion object {
        /** Ticket 14 name for the manual picker; kept for existing callers. */
        val TARGETED: ExternalAnnotationScope get() = MANUAL
    }
}

/** Song information that may leave the app. Never contains a file locator. */
data class ExternalAnnotationSong(
    val title: String,
    val artist: String? = null,
    val durationMs: Long? = null,
)

/** Wording used for the generated prompt, matching the displayed lyrics. */
enum class ExternalAnnotationPromptLanguage {
    ENGLISH,
    JAPANESE,
}

/**
 * One selectable target. [line] is the one-based number in the generated prompt,
 * never a source-file or metadata row number. [text] is an exact excerpt of the
 * original line, including sung form and case. Repeated identical excerpts keep
 * distinct [utf16Start] values, so the same chip is never silently bound to its
 * first occurrence. [lexemeId] links a recognized occurrence to the shared
 * study projection; unrecognized text stays selectable with a null id.
 */
data class ExternalTarget(
    val line: Int,
    val text: String,
    val utf16Start: Int,
    val utf16End: Int,
    val occurrenceId: Long? = null,
    val occurrenceInLine: Int = 1,
    val occurrencesInLine: Int = 1,
    val lexemeId: Long? = null,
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

    fun promptLabelFor(language: ExternalAnnotationPromptLanguage): String = when (language) {
        ExternalAnnotationPromptLanguage.ENGLISH ->
            "line $line (occurrence $occurrenceInLine of $occurrencesInLine in this line) \"$text\""
        ExternalAnnotationPromptLanguage.JAPANESE ->
            "第${line}行（この行の${occurrenceInLine}/${occurrencesInLine}番目）「$text」"
    }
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
        val lineOccurrences = occurrencesByLine[line.lyricLineId].orEmpty()
        val occurrences = lineOccurrences.map { lexeme ->
            PracticeWordOccurrence(
                occurrenceId = lexeme.occurrenceId,
                utf16Start = lexeme.utf16Start,
                utf16End = lexeme.utf16End,
                surface = lexeme.surface,
            )
        }
        val lexemeByOccurrenceId = lineOccurrences.associate { it.occurrenceId to it.lexemeId }
        val tokens = tokenizePracticeWords(line.normalizedText, occurrences).tokens
        val totals = tokens.groupingBy { it.text.lowercase(Locale.ROOT) }.eachCount()
        val seen = mutableMapOf<String, Int>()
        tokens.map { token ->
            val key = token.text.lowercase(Locale.ROOT)
            val ordinal = (seen[key] ?: 0) + 1
            seen[key] = ordinal
            ExternalTarget(
                line = index + 1,
                text = line.normalizedText.substring(token.utf16Start, token.utf16End),
                utf16Start = token.utf16Start,
                utf16End = token.utf16End,
                occurrenceId = token.occurrenceId,
                occurrenceInLine = ordinal,
                occurrencesInLine = totals[key] ?: 1,
                lexemeId = token.occurrenceId?.let { lexemeByOccurrenceId[it] },
            )
        }
    }
}

/**
 * Ticket 17: filters occurrence targets through the shared study projection.
 * Only recognized positions whose Lexeme row is in scope (or still unmastered)
 * contribute; unrecognized text never invents a learning record. The marker
 * display switch is not an input, so turning underlines off changes nothing.
 */
internal fun externalAnnotationTargetsForScope(
    scope: ExternalAnnotationScope,
    targets: List<ExternalTarget>,
    studyRows: Map<Long, StudyScopeRow>,
): List<ExternalTarget> = when (scope) {
    ExternalAnnotationScope.ALL, ExternalAnnotationScope.MANUAL -> targets
    ExternalAnnotationScope.IN_SCOPE -> targets.filter { target ->
        target.lexemeId?.let { studyRows[it]?.isInScope } == true
    }
    ExternalAnnotationScope.UNMASTERED -> targets.filter { target ->
        target.lexemeId?.let { studyRows[it]?.isMarked } == true
    }
}

/** Picks English or Japanese wording for the prompt from the Song/lyrics. */
internal fun externalAnnotationPromptLanguage(
    lines: List<LyricLineEntity>,
    language: String? = null,
): ExternalAnnotationPromptLanguage {
    val explicit = language?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val tag = explicit.ifBlank {
        lines.sortedBy { it.lineOrder }
            .firstOrNull { it.language?.isNotBlank() == true }
            ?.language
            ?.trim()
            ?.lowercase(Locale.ROOT)
            .orEmpty()
    }
    return if (tag.startsWith("ja")) {
        ExternalAnnotationPromptLanguage.JAPANESE
    } else {
        ExternalAnnotationPromptLanguage.ENGLISH
    }
}

/**
 * Generates one clipboard payload. The instruction and JSON contract are shared
 * by both buttons; only the song-information and numbered-original-lyrics block
 * is added by the explicit full-lyrics action.
 */
internal fun buildExternalAnnotationPrompt(
    scope: ExternalAnnotationScope,
    song: ExternalAnnotationSong,
    lines: List<LyricLineEntity>,
    targets: List<ExternalTarget>,
    includeLyrics: Boolean,
    language: String? = null,
): String {
    if (scope != ExternalAnnotationScope.ALL && targets.isEmpty()) {
        throw IllegalArgumentException("Targeted annotations require at least one selection")
    }
    val ordered = lines.sortedBy { it.lineOrder }
    val promptLanguage = externalAnnotationPromptLanguage(lines, language)
    val request = when (promptLanguage) {
        ExternalAnnotationPromptLanguage.ENGLISH -> when (scope) {
            ExternalAnnotationScope.ALL ->
                "Using the English lyrics and the available recording, locate every meaningful word or phrase in each line as it is actually sung."
            else ->
                "Using the English lyrics and the available recording, locate these words or phrases as they are actually sung: " +
                    targets.joinToString(", ") { it.promptLabelFor(promptLanguage) } + "."
        }
        ExternalAnnotationPromptLanguage.JAPANESE -> when (scope) {
            ExternalAnnotationScope.ALL ->
                "提供された日本語の歌詞と利用可能な録音をもとに、実際に歌われている各句の意味のある語やフレーズをすべて特定してください。"
            else ->
                "提供された日本語の歌詞と利用可能な録音をもとに、次の語やフレーズを実際に歌われているとおりに特定してください：" +
                    targets.joinToString("、") { it.promptLabelFor(promptLanguage) } + "。"
        }
    }
    val rules = when (promptLanguage) {
        ExternalAnnotationPromptLanguage.ENGLISH -> """
            text must be an exact excerpt from the original line, preserving the sung spelling and capitalization; when the same word repeats, distinguish the occurrences by line and context instead of always binding the first one.
            Numbering starts at 1 and follows the original line order; do not use source-file line numbers, metadata rows, or translation rows.
            Start and end times are integer milliseconds from the beginning of the recording; the start is inclusive and the end is exclusive.
            When there is no audio or word-level timing, or when the boundary precision is uncertain, set estimated to true; the estimated field may be omitted, but do not claim unverified timing as confirmed.
            Output only JSON with the following structure; the example values are not annotation evidence:
            $ANNOTATION_CONTRACT
        """.trimIndent()
        ExternalAnnotationPromptLanguage.JAPANESE -> """
            text は原文からの正確な抜粋とし、歌われた語形と大文字・小文字を保持してください。同じ語が繰り返される場合は、行と文脈で出現を区別し、常に最初の出現に結び付けないでください。
            番号は 1 から始め、原文の行順に従ってください。元ファイルの行番号、メタデータ行、翻訳行は使用しないでください。
            開始・終了時間は録音の先頭からの整数ミリ秒とし、開始は含み、終了は含みません。
            音声や単語単位の時間がない場合、または境界の精度が不確かな場合は estimated を true にしてください。estimated は省略できますが、未確認の時間を確認済みと主張しないでください。
            次の構造の JSON のみを出力してください。例の数値は注釈の根拠ではありません：
            $ANNOTATION_CONTRACT
        """.trimIndent()
    }
    val basic = request + "\n" + rules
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
