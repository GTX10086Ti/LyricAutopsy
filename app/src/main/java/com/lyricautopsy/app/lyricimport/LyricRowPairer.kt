package com.lyricautopsy.app.lyricimport

/**
 * Pairs companion translation rows for [LyricSplitRule.SAME_TIME] and
 * [LyricSplitRule.UNTIMED_NEXT] after inline splitting and before playback
 * order, languages and derived ends.
 */
internal object LyricRowPairer {
    data class SplitRow(
        val line: ParsedLyricLine,
        val split: LrcRuleSplitter.SplitResult,
        val translationLineNumber: Int? = null,
    )

    sealed interface Outcome {
        data class Success(val rows: List<SplitRow>) : Outcome
        data class Error(val message: String) : Outcome
    }

    fun pair(rule: LyricSplitRule, globalOffsetMs: Long, rows: List<SplitRow>): Outcome =
        when (rule) {
            LyricSplitRule.SAME_TIME -> pairSameTime(rows)
            LyricSplitRule.UNTIMED_NEXT -> pairUntimedNext(rows)
            else -> Outcome.Success(rows)
        }

    private fun pairSameTime(rows: List<SplitRow>): Outcome {
        // Group by effective millisecond, not adjacency: multi-timestamp expansion
        // interleaves starts of one source row, so equal starts may be non-adjacent.
        // LinkedHashMap keeps the source order of each start's first text row.
        val groups = LinkedHashMap<Long, MutableList<SplitRow>>()
        rows.forEach { row ->
            if (row.line.isUntimedText) {
                return Outcome.Error(untimedNeedsTimestamp(row.line.lineNumber))
            }
            groups.getOrPut(row.line.pairingStartMs) { mutableListOf() } += row
        }
        val merged = mutableListOf<SplitRow>()
        groups.values.forEach { group ->
            if (group.size >= 3) {
                return Outcome.Error(extraSameTimeTranslation(group[2].line.lineNumber))
            }
            merged += if (group.size == 2) {
                group[0].withTranslationFrom(group[1])
            } else {
                group[0]
            }
        }
        return Outcome.Success(merged)
    }

    private fun pairUntimedNext(rows: List<SplitRow>): Outcome {
        val merged = mutableListOf<SplitRow>()
        var index = 0
        while (index < rows.size) {
            val line = rows[index]
            if (line.line.isUntimedText) {
                return Outcome.Error(unpairedUntimed(line.line.lineNumber))
            }
            var groupEnd = index + 1
            while (
                groupEnd < rows.size &&
                rows[groupEnd].line.lineNumber == line.line.lineNumber &&
                !rows[groupEnd].line.isUntimedText
            ) {
                groupEnd += 1
            }
            val translation = rows.getOrNull(groupEnd)?.takeIf { it.line.isUntimedText }
            if (translation != null) {
                for (groupIndex in index until groupEnd) {
                    merged += rows[groupIndex].withTranslationFrom(translation)
                }
                index = groupEnd + 1
            } else {
                for (groupIndex in index until groupEnd) {
                    merged += rows[groupIndex]
                }
                index = groupEnd
            }
        }
        return Outcome.Success(merged)
    }

    private fun SplitRow.withTranslationFrom(translation: SplitRow): SplitRow {
        if (split.translationText != null) return this
        return copy(
            split = split.copy(
                translationText = translation.split.normalizedOriginal,
            ),
            translationLineNumber = translation.line.lineNumber,
        )
    }

    private fun extraSameTimeTranslation(lineNumber: Int): String =
        "第 $lineNumber 行：同一时间戳下不支持额外的译文行。"

    private fun unpairedUntimed(lineNumber: Int): String =
        "第 $lineNumber 行：未配对的无时间译文。请检查拆分规则或修正 LRC。"

    private fun untimedNeedsTimestamp(lineNumber: Int): String =
        "第 $lineNumber 行缺少时间戳。请检查拆分规则或修正 LRC。"
}

internal val ParsedLyricLine.pairingStartMs: Long
    get() = unclampedStartTimeMs